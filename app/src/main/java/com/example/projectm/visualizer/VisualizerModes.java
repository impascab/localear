package com.example.projectm.visualizer;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import nl.neerdael.projectm.core.ProjectMJNI;
import nl.neerdael.projectm.core.modes.engine.CustomModeEngine;

/**
 * The "Visualizer" choice: MilkDrop presets, our own styles (the custom mode engine), or a mix in
 * which every Nth change is one of our styles. Runs on the UI thread.
 *
 * While one of our styles plays, projectM's own automatic change is off; this class times the
 * style (preset duration, at least the style's minimum duration) and returns to projectM with a
 * hard cut.
 */
final class VisualizerModes {
    private static final String TAG = "VisualizerModes";
    static final String PREF_SOURCE = "visualizer_source";
    static final String PREF_MIXED_EVERY = "visualizer_mixed_every";
    static final String PREF_TOO_SLOW = "visualizer_modes_too_slow_v3";
    static final String PREF_BUILD = "visualizer_modes_build";
    static final int SOURCE_MILKDROP = 0;
    static final int SOURCE_OURS = 1;
    static final int SOURCE_MIXED = 2;
    static final String[] SOURCE_LABELS = {"MilkDrop", "Our styles", "Mixed"};
    /** A style below this share of the target frame rate at the lowest resolution is too slow. */
    private static final float SLOW_SHARE = 0.5f;
    private static final int SLOW_SECONDS = 10;
    /** Samples ignored after a style starts (program and texture loading). */
    private static final int WARMUP_SAMPLES = 3;

    interface Host {
        boolean autoChange();
        int presetDurationSeconds();
        float targetFps();
        boolean atLowestResolution();
        /** Surface heights our styles may use, ascending; the first is the floor (720p). */
        int[] styleHeights();
        void setStyleHeight(int height);
        boolean atFullInternalScale();
        /** A style starts (true) or MilkDrop returns (false): the host sizes the surface. */
        void onStyleActive(boolean active);

        /** The title line: the style's name, or null to show the MilkDrop preset again. */
        void showTitle(String title);
    }

    private final CustomModeEngine engine;
    private final SharedPreferences prefs;
    private final Handler handler;
    private final Host host;
    private int source;
    private String current;  // the style playing, null for MilkDrop
    private int ourIndex = -1;
    private String lastStyle;  // the style shown last (Mixed: the next one follows it)
    private int milkdropItems = 1;  // MilkDrop presets shown since the last style, incl. this one (Mixed)
    private boolean expectingReturnChange;
    private int slowSamples;
    private int samplesInMode;
    private final Runnable timeUp = this::onTimeUp;
    /** Uptime at which {@link #timeUp} runs, 0 when it is not scheduled. */
    private long timerDue;
    /** Time left on the timer while the app is paused, -1 when none was running. */
    private long pausedLeft = -1;
    private boolean paused;

    VisualizerModes(CustomModeEngine engine, SharedPreferences prefs, Handler handler, Host host) {
        this.engine = engine;
        this.prefs = prefs;
        this.handler = handler;
        this.host = host;
        source = Math.max(0, Math.min(2, prefs.getInt(PREF_SOURCE, SOURCE_MILKDROP)));
    }

    /**
     * Too-slow marks, resolutions and scales describe one build of the styles: a different build
     * (new shaders) starts with every style eligible again.
     */
    void resetIfBuildChanged(long buildStamp) {
        if (prefs.getLong(PREF_BUILD, 0) == buildStamp) return;
        SharedPreferences.Editor edit = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith("visualizer_modes_too_slow") || key.startsWith("style_level_")
                    || key.startsWith("style_cap_") || key.startsWith("style_scale_")) {
                edit.remove(key);
            }
        }
        edit.putLong(PREF_BUILD, buildStamp).apply();
        Log.i(TAG, "New build: every style eligible again");
    }

    int source() {
        return source;
    }

    boolean available() {
        return engine != null && !engine.modes().isEmpty();
    }

    private String pinned;

    /** Diagnostics: play only this style (no timing, no too-slow marking). */
    void pin(String modeId) {
        pinned = modeId;
        if (modeId != null) playStyle(modeId);
    }

    /** Applies the saved choice at startup. */
    void start() {
        if (pinned != null) return;
        if (source == SOURCE_OURS && available()) playStyle(nextStyle(1));
    }

    void setSource(int newSource) {
        source = newSource;
        prefs.edit().putInt(PREF_SOURCE, newSource).apply();
        milkdropItems = 1;
        if (newSource == SOURCE_OURS) {
            if (current == null) playStyle(nextStyle(1));
        } else if (newSource == SOURCE_MILKDROP) {
            if (current != null) backToMilkDrop();
        }
        // Mixed keeps whatever plays now and counts from here.
        if (!holdsAutoChange()) {
            cancelTimer();
            ProjectMJNI.setAutoChange(host.autoChange());
        }
    }

    boolean isPlaying(String modeId) {
        return current != null && current.equals(modeId);
    }

    /** The menu's line under a playing style ("One of our 4 styles"); null while MilkDrop plays. */
    String styleMeta() {
        return current == null ? null : styleMeta(playable().size());
    }

    static String styleMeta(int count) {
        return count == 1 ? "Our style" : "One of our " + count + " styles";
    }

    String currentStyleName() {
        CustomModeEngine.ModeInfo info = info(current);
        return info == null ? null : info.name;
    }

    /**
     * Remote Right / next. Returns false to let the caller run the MilkDrop default, also when
     * "Our styles" has nothing playable (every style too slow or failed, or none loaded): that
     * source then behaves like MilkDrop.
     */
    boolean next() {
        if (source == SOURCE_OURS) return playOrLeave(nextStyle(1));
        if (source == SOURCE_MIXED) {
            if (current != null) {
                backToMilkDrop();
                return true;
            }
            if (milkdropItems >= mixedEvery() - 1 && available()) {
                String style = nextStyle(1);
                if (style != null) {
                    playStyle(style);
                    return true;
                }
            }
        }
        return false;
    }

    /** Remote Left / previous. Returns false to let the caller run the MilkDrop default. */
    boolean previous() {
        if (source == SOURCE_OURS) return playOrLeave(nextStyle(-1));
        if (source == SOURCE_MIXED && current != null) {
            stopStyle();
            ProjectMJNI.previousPreset(true);
            return true;
        }
        return false;
    }

    /**
     * Plays {@code style}; without one, a playing style returns to MilkDrop (a fresh preset). Returns
     * false when nothing changed, so the caller runs the MilkDrop default.
     */
    private boolean playOrLeave(String style) {
        if (style == null && current == null) return false;
        playStyle(style);
        return true;
    }

    /** projectM started another preset (automatic or manual). */
    void onMilkDropPresetChanged() {
        if (expectingReturnChange) {
            expectingReturnChange = false;
            return;
        }
        if (source != SOURCE_MIXED || current != null) return;
        milkdropItems++;
        if (milkdropItems >= mixedEvery() - 1 && host.autoChange() && available()) {
            // The next automatic change is one of ours: let this preset play its time first.
            ProjectMJNI.setAutoChange(false);
            cancelTimer();
            startTimer(host.presetDurationSeconds() * 1000L);
        }
    }

    /** Preset duration or Auto change changed. */
    void onTimingChanged() {
        if (current != null) {
            ProjectMJNI.setAutoChange(false);
            schedule();
        } else if (source == SOURCE_MIXED && milkdropItems >= mixedEvery() - 1) {
            cancelTimer();
            ProjectMJNI.setAutoChange(false);
            if (host.autoChange()) startTimer(host.presetDurationSeconds() * 1000L);
        }
    }

    /** Whether projectM's own automatic change must stay off now. */
    boolean holdsAutoChange() {
        return current != null || (source == SOURCE_MIXED && milkdropItems >= mixedEvery() - 1);
    }

    /** One-second frame-rate sample of a style (UI thread). */
    void onStyleFps(String modeId, float fps) {
        if (current == null || !current.equals(modeId) || pinned != null) return;
        if (++samplesInMode <= WARMUP_SAMPLES) return;
        float scale = engine.internalScale();
        if (Math.abs(scale - prefs.getFloat("style_scale_" + modeId, 1f)) > 0.01f) {
            prefs.edit().putFloat("style_scale_" + modeId, scale).apply();  // start there next time
        }
        adjustHeight(modeId, fps);
        // too slow only at the lowest surface height AND the lowest internal scale: the 10 slow
        // seconds count from the last height change (adjustHeight resets them)
        if (level == 0 && host.atLowestResolution() && fps < host.targetFps() * SLOW_SHARE) {
            if (++slowSamples >= SLOW_SECONDS) {
                Log.w(TAG, String.format(Locale.US, "Style %s too slow here (%.1f fps at the lowest resolution)",
                        modeId, fps));
                Set<String> slow = new HashSet<>(prefs.getStringSet(PREF_TOO_SLOW, new HashSet<>()));
                slow.add(modeId);
                prefs.edit().putStringSet(PREF_TOO_SLOW, slow).apply();
                if (source == SOURCE_OURS) {
                    String style = nextStyle(1);
                    if (style != null && !style.equals(modeId)) playStyle(style);
                    else backToMilkDrop();
                } else {
                    backToMilkDrop();
                }
            }
        } else {
            slowSamples = 0;
        }
    }

    // --- per-style resolution: start at the highest height that held the target, probe one step up
    //     after 10 good seconds, step down after misses; never below the floor (index 0) ---
    private int level;
    private boolean probing;
    private int goodSamples;
    private int missSamples;

    private void startHeight(String id) {
        int[] heights = host.styleHeights();
        level = Math.max(0, Math.min(prefs.getInt("style_level_" + id, 0), heights.length - 1));
        probing = false;
        goodSamples = missSamples = 0;
        slowSamples = 0;
        host.setStyleHeight(heights[level]);
    }

    private void adjustHeight(String id, float fps) {
        int[] heights = host.styleHeights();
        float target = host.targetFps();
        if (fps < target * 0.9f) {
            goodSamples = 0;
            if (++missSamples >= (probing ? 3 : 4) && level > 0) {
                level--;
                prefs.edit().putInt("style_level_" + id, level)
                        .putInt("style_cap_" + id, probing ? level : prefs.getInt("style_cap_" + id, heights.length - 1))
                        .apply();
                Log.i(TAG, String.format(Locale.US, "Style %s: %dp missed %.0f fps (%.1f), back to %dp",
                        id, heights[level + 1], target, fps, heights[level]));
                probing = false;
                missSamples = 0;
                samplesInMode = 0;
                slowSamples = 0;
                host.setStyleHeight(heights[level]);
            }
            return;
        }
        missSamples = 0;
        if (fps < target * 0.97f || !host.atFullInternalScale()) {
            goodSamples = 0;
            return;
        }
        if (++goodSamples < 10) return;
        goodSamples = 0;
        if (probing) {
            probing = false;
            prefs.edit().putInt("style_level_" + id, level).apply();
            Log.i(TAG, "Style " + id + " holds " + heights[level] + "p");
        }
        int cap = prefs.getInt("style_cap_" + id, heights.length - 1);
        if (level + 1 < heights.length && level + 1 <= cap) {
            level++;
            probing = true;
            samplesInMode = 0;
            slowSamples = 0;
            Log.i(TAG, "Style " + id + ": trying " + heights[level] + "p");
            host.setStyleHeight(heights[level]);
        }
    }

    void clearTooSlow() {
        prefs.edit().remove(PREF_TOO_SLOW).apply();
    }

    int tooSlowCount() {
        return prefs.getStringSet(PREF_TOO_SLOW, new HashSet<>()).size();
    }

    /**
     * Value of Settings › Skipped presets: skipped MilkDrop presets and our styles marked too slow
     * (Reset clears both), or "None".
     */
    static String skippedValue(int presets, int styles, NumberFormat format) {
        if (presets <= 0 && styles <= 0) return "None";
        StringBuilder out = new StringBuilder();
        if (presets > 0) out.append(format.format(presets));
        if (styles > 0) {
            if (out.length() > 0) out.append(" + ");
            out.append(format.format(styles)).append(styles == 1 ? " style" : " styles");
        }
        return out.append("  ·  Reset").toString();
    }

    /**
     * The app went to the background: the style rotation stops with it (no style changes while
     * nobody watches; the GL view does not render then either).
     */
    void pause() {
        if (paused) return;
        paused = true;
        pausedLeft = timerDue == 0 ? -1 : Math.max(0, timerDue - SystemClock.uptimeMillis());
        handler.removeCallbacks(timeUp);
        timerDue = 0;
    }

    /** Back in the foreground: the rotation continues with the time that was left. */
    void resume() {
        if (!paused) return;
        paused = false;
        long left = pausedLeft;
        pausedLeft = -1;
        if (left >= 0) startTimer(left);
    }

    private void startTimer(long delayMs) {
        handler.removeCallbacks(timeUp);
        if (paused) {  // scheduled while paused (e.g. a setting changed): runs after resume
            pausedLeft = delayMs;
            timerDue = 0;
            return;
        }
        timerDue = SystemClock.uptimeMillis() + delayMs;
        handler.postDelayed(timeUp, delayMs);
    }

    private void cancelTimer() {
        handler.removeCallbacks(timeUp);
        timerDue = 0;
        pausedLeft = -1;
    }

    private void onTimeUp() {
        timerDue = 0;
        if (!host.autoChange() || pinned != null) return;
        if (current != null) {
            if (source == SOURCE_OURS) playStyle(nextStyle(1));
            else backToMilkDrop();
        } else if (source == SOURCE_MIXED && available()) {
            String style = nextStyle(1);
            if (style != null) playStyle(style);
        }
    }

    private int mixedEvery() {
        return Math.max(2, prefs.getInt(PREF_MIXED_EVERY, 4));
    }

    private List<CustomModeEngine.ModeInfo> playable() {
        List<CustomModeEngine.ModeInfo> list = new ArrayList<>();
        if (engine == null) return list;
        Set<String> slow = prefs.getStringSet(PREF_TOO_SLOW, new HashSet<>());
        for (CustomModeEngine.ModeInfo info : engine.modes()) {
            if (!slow.contains(info.id) && !engine.hasFailed(info.id)) list.add(info);
        }
        return list;
    }

    private String nextStyle(int step) {
        List<CustomModeEngine.ModeInfo> list = playable();
        if (list.isEmpty()) return null;
        List<String> ids = new ArrayList<>();
        for (CustomModeEngine.ModeInfo info : list) ids.add(info.id);
        String anchor = current != null ? current : lastStyle;
        ourIndex = pick(ids, anchor, ourIndex, step);
        return ids.get(ourIndex);
    }

    /**
     * Index of the style {@code step} away from {@code anchor} (the playing style, or the last one
     * when MilkDrop plays in between). An anchor that left the list (marked too slow) is replaced by
     * the style that took its place, {@code anchorIndex}. Without any anchor: the first (or last).
     */
    static int pick(List<String> ids, String anchor, int anchorIndex, int step) {
        int n = ids.size();
        int index = anchor == null ? -1 : ids.indexOf(anchor);
        if (index >= 0) return ((index + step) % n + n) % n;
        if (anchor == null || anchorIndex < 0) return step >= 0 ? 0 : n - 1;
        int successor = Math.min(anchorIndex, n);  // the entry after the removed one now sits here
        return (((step > 0 ? successor : successor + step)) % n + n) % n;
    }

    private CustomModeEngine.ModeInfo info(String id) {
        if (id == null || engine == null) return null;
        for (CustomModeEngine.ModeInfo info : engine.modes()) if (info.id.equals(id)) return info;
        return null;
    }

    private void playStyle(String id) {
        if (id == null) {
            if (current != null) backToMilkDrop();
            return;
        }
        if (current == null) {
            ProjectMJNI.setAutoChange(false);
            host.onStyleActive(true);
        }
        current = id;
        lastStyle = id;
        slowSamples = 0;
        samplesInMode = 0;
        milkdropItems = 0;
        engine.rememberScale(id, prefs.getFloat("style_scale_" + id, 1f));
        engine.select(id);
        startHeight(id);
        CustomModeEngine.ModeInfo info = info(id);
        Log.i(TAG, "Style " + id + " (" + SOURCE_LABELS[source] + ", item " + (ourIndex + 1) + " of "
                + playable().size() + ")");
        host.showTitle(info == null ? id : info.name);
        schedule();
    }

    private void schedule() {
        cancelTimer();
        if (current == null || !host.autoChange()) return;
        CustomModeEngine.ModeInfo info = info(current);
        int seconds = Math.max(host.presetDurationSeconds(), info == null ? 0 : info.minDurationSeconds);
        startTimer(seconds * 1000L);
    }

    private void stopStyle() {
        cancelTimer();
        current = null;
        milkdropItems = 1;
        engine.select(null);
        host.onStyleActive(false);
        ProjectMJNI.setAutoChange(host.autoChange());
        host.showTitle(null);
        expectingReturnChange = true;
    }

    private void backToMilkDrop() {
        stopStyle();
        ProjectMJNI.randomPreset(true);  // hard cut into a fresh preset
    }
}
