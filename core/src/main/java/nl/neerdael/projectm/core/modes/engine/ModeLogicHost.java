package nl.neerdael.projectm.core.modes.engine;

import android.util.Log;

import nl.neerdael.projectm.core.audio.AudioFeatureTap;
import nl.neerdael.projectm.core.audio.AudioFeatures;
import nl.neerdael.projectm.core.modes.logic.ModeLogic;
import nl.neerdael.projectm.core.modes.logic.ModeLogics;

/**
 * Runs the active style's CPU logic (modes/logic) once per frame and feeds its uniforms, caption
 * and render scale to the engine. Audio comes from the process-wide {@link AudioFeatureTap}.
 */
final class ModeLogicHost implements ModeLogic.UniformSink {
    private static final String TAG = "CustomModeEngine";
    private static final AudioFeatureTap TAP = new AudioFeatureTap();

    private ModeLogic logic;
    private UniformStore store;
    private float renderScale = 1f;
    private String caption = "";
    private float captionAlpha;
    private float audioLevel;

    /** The tap the app's audio capture feeds (TV Visualizer and phone PCM paths). */
    static AudioFeatureTap tap() {
        return TAP;
    }

    void start(String logicName, String modeId, float defaultScale) {
        logic = ModeLogics.create(logicName, defaultScale);
        caption = "";
        captionAlpha = 0f;
    }

    void stop() {
        logic = null;
    }

    /**
     * Returns the render scale the logic chose this frame (manifest default if it set none).
     * {@code modeTime} stays a double: as a float it loses sub-frame precision after hours (judder).
     */
    float update(double modeTime, float dt, UniformStore uniforms, float defaultScale) {
        store = uniforms;
        renderScale = defaultScale;
        AudioFeatures a = TAP.latest();
        if (a != null) {
            if (a.wave != null) uniforms.setArray("W", a.wave, 64);
            if (a.spectrum != null) uniforms.setArray("SP", a.spectrum, 16);
            audioLevel = a.silent ? 0f : Math.max(a.bass, Math.max(a.mid, a.high));
        } else {
            audioLevel = 0f;
        }
        if (logic != null) {
            try {
                logic.update(modeTime, dt, a, this);
            } catch (RuntimeException e) {
                Log.w(TAG, "Style logic failed", e);
                logic = null;
            }
        }
        return renderScale;
    }

    float audioLevel() {
        return audioLevel;
    }

    String captionText() {
        return caption;
    }

    float captionAlpha() {
        return captionAlpha;
    }

    // --- UniformSink ----------------------------------------------------------------------------

    @Override
    public void set1f(String n, float x) {
        store.set(n, x);
    }

    @Override
    public void set2f(String n, float x, float y) {
        store.set(n, x, y);
    }

    @Override
    public void set3f(String n, float x, float y, float z) {
        store.set(n, x, y, z);
    }

    @Override
    public void set4f(String n, float x, float y, float z, float w) {
        store.set(n, x, y, z, w);
    }

    @Override
    public void label(String text, float alpha) {
        caption = text == null ? "" : text;
        captionAlpha = alpha;
    }

    @Override
    public void renderScale(float s) {
        if (s > 0f && s <= 1f) renderScale = s;
    }
}
