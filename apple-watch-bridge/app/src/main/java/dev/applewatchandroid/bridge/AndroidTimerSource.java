package dev.applewatchandroid.bridge;

import org.xmlpull.v1.XmlPullParser;

import java.io.*;
import java.util.*;

/** Reads the same fixed device-protected Clock preferences as World Clock, without editing them. */
final class AndroidTimerSource {
    static List<AndroidTimerPreferences.Timer> decode(byte[] xml) throws Exception {
        if (xml.length == 0) throw new IOException("Clock source unavailable");
        var parser = android.util.Xml.newPullParser();
        parser.setInput(new ByteArrayInputStream(xml), "UTF-8");
        Map<String, Object> values = new HashMap<>();
        while (parser.nextToken() != XmlPullParser.END_DOCUMENT) {
            if (parser.getEventType() == XmlPullParser.DOCDECL)
                throw new IOException("Clock declarations rejected");
            if (parser.getEventType() != XmlPullParser.START_TAG) continue;
            if (parser.getDepth() == 1 && !"map".equals(parser.getName()))
                throw new IOException("Clock format unavailable");
            if (parser.getDepth() != 2) continue;
            String key = parser.getAttributeValue(null, "name"), tag = parser.getName();
            if ("timers_list".equals(key)) {
                if (!"set".equals(tag) || values.containsKey(key))
                    throw new IOException("Clock timer index unavailable");
                Set<String> ids = new HashSet<>();
                while (parser.nextToken() != XmlPullParser.END_TAG || parser.getDepth() != 2) {
                    if (parser.getEventType() == XmlPullParser.END_DOCUMENT
                            || parser.getEventType() == XmlPullParser.DOCDECL)
                        throw new IOException("Clock index incomplete");
                    if (parser.getEventType() == XmlPullParser.START_TAG) {
                        if (parser.getDepth() != 3
                                || !"string".equals(parser.getName())
                                || !ids.add(parser.nextText())
                                || ids.size() > 100) throw new IOException("Clock index invalid");
                    }
                }
                values.put(key, ids);
            } else if (key != null
                    && key.matches(
                            "timer_(?:state|setup_timet|original_timet|start_time|time_left|label)_[0-9]{1,10}")) {
                if (values.containsKey(key)) throw new IOException("Duplicate Clock field");
                if ("string".equals(tag)) values.put(key, parser.nextText());
                else if ("int".equals(tag) || "long".equals(tag))
                    values.put(key, Long.parseLong(parser.getAttributeValue(null, "value")));
                else throw new IOException("Unsupported Clock field");
            }
        }
        return AndroidTimerPreferences.decode(values, android.os.SystemClock.elapsedRealtime());
    }
}
