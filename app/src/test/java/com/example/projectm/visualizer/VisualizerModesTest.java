package com.example.projectm.visualizer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import android.content.SharedPreferences;

import java.text.NumberFormat;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

public class VisualizerModesTest {
    private static final List<String> IDS = Arrays.asList("a", "b", "c", "d");

    @Test
    public void firstPickStartsAtTheFirstOrLastStyle() {
        assertEquals(0, VisualizerModes.pick(IDS, null, -1, 1));
        assertEquals(3, VisualizerModes.pick(IDS, null, -1, -1));
    }

    @Test
    public void returningFromMilkDropContinuesAfterTheLastStyle() {
        // Mixed: a, MilkDrop..., then the next style must be b, then c (not a again).
        assertEquals(1, VisualizerModes.pick(IDS, "a", 0, 1));
        assertEquals(2, VisualizerModes.pick(IDS, "b", 1, 1));
        assertEquals(0, VisualizerModes.pick(IDS, "d", 3, 1));
        assertEquals(3, VisualizerModes.pick(IDS, "a", 0, -1));
    }

    @Test
    public void aStyleMarkedTooSlowIsFollowedByItsSuccessor() {
        // "b" (index 1) left the list: c now sits at index 1 and plays next.
        List<String> without = Arrays.asList("a", "c", "d");
        assertEquals(1, VisualizerModes.pick(without, "b", 1, 1));
        assertEquals(0, VisualizerModes.pick(without, "b", 1, -1));
        // the last style left: wrap to the first
        assertEquals(0, VisualizerModes.pick(Arrays.asList("a", "b", "c"), "d", 3, 1));
    }

    @Test
    public void ourStylesWithNothingPlayableFallBackToMilkDrop() {
        // modes.json failed to load (no engine / no styles) while the saved choice is "Our styles":
        // Right / Left must still change the MilkDrop preset (the Visualizer row is hidden then)
        FakePrefs prefs = new FakePrefs();
        prefs.values.put(VisualizerModes.PREF_SOURCE, VisualizerModes.SOURCE_OURS);
        VisualizerModes modes = new VisualizerModes(null, prefs, null, null);
        assertEquals(VisualizerModes.SOURCE_OURS, modes.source());
        assertFalse(modes.next());
        assertFalse(modes.previous());
        prefs.values.put(VisualizerModes.PREF_SOURCE, VisualizerModes.SOURCE_MIXED);
        VisualizerModes mixed = new VisualizerModes(null, prefs, null, null);
        assertFalse(mixed.next());
        assertFalse(mixed.previous());
    }

    @Test
    public void skippedValueCountsStylesMarkedTooSlow() {
        NumberFormat f = NumberFormat.getIntegerInstance(Locale.US);
        assertEquals("None", VisualizerModes.skippedValue(0, 0, f));
        assertEquals("1,200  ·  Reset", VisualizerModes.skippedValue(1200, 0, f));
        assertEquals("2 styles  ·  Reset", VisualizerModes.skippedValue(0, 2, f));
        assertEquals("3 + 1 style  ·  Reset", VisualizerModes.skippedValue(3, 1, f));
    }

    /** Minimal in-memory preferences (reads only; edits are ignored). */
    private static final class FakePrefs implements SharedPreferences {
        final Map<String, Object> values = new HashMap<>();

        @Override public Map<String, ?> getAll() { return values; }
        @Override public String getString(String key, String def) { return values.containsKey(key) ? (String) values.get(key) : def; }
        @SuppressWarnings("unchecked")
        @Override public Set<String> getStringSet(String key, Set<String> def) { return values.containsKey(key) ? (Set<String>) values.get(key) : def; }
        @Override public int getInt(String key, int def) { return values.containsKey(key) ? (Integer) values.get(key) : def; }
        @Override public long getLong(String key, long def) { return values.containsKey(key) ? (Long) values.get(key) : def; }
        @Override public float getFloat(String key, float def) { return values.containsKey(key) ? (Float) values.get(key) : def; }
        @Override public boolean getBoolean(String key, boolean def) { return values.containsKey(key) ? (Boolean) values.get(key) : def; }
        @Override public boolean contains(String key) { return values.containsKey(key); }
        @Override public Editor edit() { throw new UnsupportedOperationException(); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { }
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { }
    }

    @Test
    public void theMenuLineUnderAStyleCountsOurStyles() {
        org.junit.Assert.assertEquals("One of our 4 styles", VisualizerModes.styleMeta(4));
        org.junit.Assert.assertEquals("Our style", VisualizerModes.styleMeta(1));
    }
}
