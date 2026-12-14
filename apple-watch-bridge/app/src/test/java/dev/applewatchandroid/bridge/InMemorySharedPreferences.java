package dev.applewatchandroid.bridge;

import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JVM thread-safe {@link SharedPreferences} fake with strict type checks matching
 * Android {@code SharedPreferencesImpl}, shared by unit tests without Robolectric.
 */
final class InMemorySharedPreferences implements SharedPreferences {
    private final Map<String, Object> values = new HashMap<>();
    private final boolean yieldOnAccess;

    InMemorySharedPreferences() {
        this(false);
    }

    InMemorySharedPreferences(boolean yieldOnAccess) {
        this.yieldOnAccess = yieldOnAccess;
    }

    @Override
    public synchronized Map<String, ?> getAll() {
        return new HashMap<>(values);
    }

    @Override
    public synchronized String getString(String key, String defValue) {
        Object raw = values.get(key);
        if (raw == null) {
            return defValue;
        }
        return (String) raw;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Set<String> getStringSet(String key, Set<String> defValues) {
        Set<String> result;
        synchronized (this) {
            Object raw = values.get(key);
            result = raw == null ? defValues : new HashSet<>((Set<String>) raw);
        }
        if (yieldOnAccess) {
            Thread.yield();
        }
        return result;
    }

    @Override
    public synchronized int getInt(String key, int defValue) {
        Object raw = values.get(key);
        if (raw == null) {
            return defValue;
        }
        return (Integer) raw;
    }

    @Override
    public synchronized long getLong(String key, long defValue) {
        Object raw = values.get(key);
        if (raw == null) {
            return defValue;
        }
        return (Long) raw;
    }

    @Override
    public synchronized float getFloat(String key, float defValue) {
        Object raw = values.get(key);
        if (raw == null) {
            return defValue;
        }
        return (Float) raw;
    }

    @Override
    public synchronized boolean getBoolean(String key, boolean defValue) {
        Object raw = values.get(key);
        if (raw == null) {
            return defValue;
        }
        return (Boolean) raw;
    }

    @Override
    public synchronized boolean contains(String key) {
        return values.containsKey(key);
    }

    @Override
    public Editor edit() {
        return new InMemoryEditor();
    }

    @Override
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {
    }

    @Override
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {
    }

    private final class InMemoryEditor implements Editor {
        private final Map<String, Object> staged = new HashMap<>();
        private final Set<String> removals = new HashSet<>();
        private boolean clearAll;

        @Override public Editor putString(String key, String value) { staged.put(key, value); return this; }
        @Override public Editor putStringSet(String key, Set<String> v) {
            staged.put(key, v == null ? null : new HashSet<>(v));
            return this;
        }
        @Override public Editor putInt(String key, int value) { staged.put(key, value); return this; }
        @Override public Editor putLong(String key, long value) { staged.put(key, value); return this; }
        @Override public Editor putFloat(String key, float value) { staged.put(key, value); return this; }
        @Override public Editor putBoolean(String key, boolean value) { staged.put(key, value); return this; }
        @Override public Editor remove(String key) { removals.add(key); return this; }
        @Override public Editor clear() { clearAll = true; return this; }
        @Override public boolean commit() { apply(); return true; }

        @Override
        public void apply() {
            if (yieldOnAccess) {
                Thread.yield();
            }
            synchronized (InMemorySharedPreferences.this) {
                if (clearAll) {
                    values.clear();
                }
                for (String key : removals) {
                    values.remove(key);
                }
                for (Map.Entry<String, Object> e : staged.entrySet()) {
                    if (e.getValue() == null) {
                        values.remove(e.getKey());
                    } else {
                        values.put(e.getKey(), e.getValue());
                    }
                }
            }
        }
    }
}
