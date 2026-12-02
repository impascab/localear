package nl.neerdael.projectm.core;

import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.util.Log;

import nl.neerdael.projectm.core.modes.engine.CustomModeEngine;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Thin GL-thread bridge to the native engine. The render size equals the surface size, which
 * {@link VisualizerView} controls through the hardware scaler, so no viewport tricks are needed.
 */
public class VisualizerRenderer implements GLSurfaceView.Renderer {
    private static final String TAG = "VisualizerRenderer";

    /** Called on the GL thread; implementations should hand off to the UI thread. */
    public interface StatsListener {
        void onFpsSample(float fps);
        void onPresetChanged();
    }

    /** Managed clients acknowledge fresh memory budgets before the first frame of a new GL context. */
    public interface BudgetStatsListener extends StatsListener {
        void onRenderBudgetRequested(long generation);
        default void onBudgetFpsSample(float fps, long generation, int width, int height) {
            onFpsSample(fps);
        }
    }

    /**
     * Optional listener for frames drawn by the custom mode engine. Its samples must not be
     * treated as projectM samples (a slow custom mode is never "skipped" through projectM).
     */
    public interface CustomModeStatsListener {
        void onCustomModeFps(String modeId, float fps, int width, int height);
    }

    private final StatsListener listener;
    private volatile CustomModeEngine customEngine;
    private volatile CustomModeStatsListener customListener;
    private long customWindowStart;
    private long customLastFrame;
    private int customFrames;
    private String customWindowMode;
    private int lastPresetChange = Integer.MIN_VALUE;
    private int statsCountdown;
    private static final int STATS_LOG_INTERVAL_S = 5;

    public VisualizerRenderer(StatsListener listener) {
        this.listener = listener;
    }

    /** Installs the engine that draws "our styles" when one is selected (additive; null = projectM only). */
    public void setCustomModeEngine(CustomModeEngine engine, CustomModeStatsListener statsListener) {
        customEngine = engine;
        customListener = statsListener;
    }

    private volatile float currentFps;
    private volatile String glRenderer = "";
    private volatile int surfaceWidth;
    private volatile int surfaceHeight;
    private long fpsWindowStart;
    private int framesInWindow;
    private long lastRenderedFrameSerial;
    private long fpsWindowGeneration;

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        glRenderer = GLES20.glGetString(GLES20.GL_RENDERER);
        Log.i(TAG, "GL: " + GLES20.glGetString(GLES20.GL_VERSION) + " | " + glRenderer);
        try {
            // The render thread is the app's critical path; keep it ahead of background work.
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not raise render thread priority", e);
        }
        ProjectMJNI.onSurfaceCreated();
        CustomModeEngine engine = customEngine;
        if (engine != null) engine.onSurfaceCreated();
        if (listener instanceof BudgetStatsListener) {
            long generation = ProjectMJNI.requireRenderBudget();
            ((BudgetStatsListener) listener).onRenderBudgetRequested(generation);
        }
        resetFrameRateWindow(System.nanoTime(), ProjectMJNI.getRenderedFrameSerial(),
                ProjectMJNI.getCompletedRenderBudgetGeneration());
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        Log.i(TAG, "Surface " + width + "x" + height);
        surfaceWidth = width;
        surfaceHeight = height;
        ProjectMJNI.onSurfaceChanged(width, height);
        resetFrameRateWindow(System.nanoTime(), ProjectMJNI.getRenderedFrameSerial(),
                ProjectMJNI.getCompletedRenderBudgetGeneration());
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        CustomModeEngine engine = customEngine;
        if (engine != null && engine.drawFrame(surfaceWidth, surfaceHeight)) {
            sampleCustomFrame(engine.activeModeId());
            return;
        }
        boolean returning = customWindowMode != null;
        customWindowMode = null;
        ProjectMJNI.onDrawFrame();
        if (returning) {
            // projectM's own window spans the custom frames: start a fresh one.
            resetFrameRateWindow(System.nanoTime(), ProjectMJNI.getRenderedFrameSerial(),
                    ProjectMJNI.getCompletedRenderBudgetGeneration());
        }

        int change = ProjectMJNI.getPresetChangeCounter();
        if (change != lastPresetChange) {
            boolean first = lastPresetChange == Integer.MIN_VALUE;
            lastPresetChange = change;
            if (!first) listener.onPresetChanged();
        }

        long completedGeneration = ProjectMJNI.getCompletedRenderBudgetGeneration();
        float sample = sampleRenderedFrameRate(System.nanoTime(), ProjectMJNI.getRenderedFrameSerial(), completedGeneration);
        if (!Float.isNaN(sample)) {
            currentFps = sample;
            if (listener instanceof BudgetStatsListener) {
                ((BudgetStatsListener) listener).onBudgetFpsSample(currentFps,
                        fpsWindowGeneration, surfaceWidth, surfaceHeight);
            } else listener.onFpsSample(currentFps);
            // Machine-readable line for tools/tv-diagnostics.sh (cheap: once every 5 s).
            if (--statsCountdown <= 0) {
                statsCountdown = STATS_LOG_INTERVAL_S;
                Log.i(TAG, String.format(java.util.Locale.US, "STATS fps=%.1f surface=%dx%d audio=%.3f",
                        currentFps, surfaceWidth, surfaceHeight, ProjectMJNI.getAudioLevel()));
            }
        }
    }

    private void sampleCustomFrame(String modeId) {
        long now = System.nanoTime();
        // A frame gap over 0.5 s is a pause (onPause/onResume), not a slow style: start a fresh window
        // rather than report ~0 fps for the window spanning it.
        boolean pauseGap = customLastFrame != 0 && now - customLastFrame > 500_000_000L;
        customLastFrame = now;
        if (modeId == null || !modeId.equals(customWindowMode) || pauseGap) {
            customWindowMode = modeId;
            customWindowStart = now;
            customFrames = 0;
            currentFps = 0;
            return;
        }
        customFrames++;
        long elapsed = now - customWindowStart;
        if (elapsed < 1_000_000_000L) return;
        float fps = customFrames * 1e9f / elapsed;
        customFrames = 0;
        customWindowStart = now;
        currentFps = fps;
        CustomModeStatsListener l = customListener;
        if (l != null) l.onCustomModeFps(modeId, fps, surfaceWidth, surfaceHeight);
        if (--statsCountdown <= 0) {
            statsCountdown = STATS_LOG_INTERVAL_S;
            CustomModeEngine engine = customEngine;
            Log.i(TAG, String.format(java.util.Locale.US, "STATS fps=%.1f surface=%dx%d render=%s audio=%.3f mode=%s",
                    fps, surfaceWidth, surfaceHeight, engine == null ? "-" : engine.renderSizeLabel(),
                    engine == null ? 0f : engine.audioLevel(), modeId));
        }
    }

    /** Deterministic sampling boundary; generation ownership is supplied by the completed native draw. */
    float sampleRenderedFrameRate(long now, long serial, long generation) {
        if (generation != fpsWindowGeneration) {
            resetFrameRateWindow(now, serial, generation);
            return Float.NaN;
        }
        framesInWindow += (int) Math.max(0, serial - lastRenderedFrameSerial);
        lastRenderedFrameSerial = serial;
        long elapsed = now - fpsWindowStart;
        if (elapsed < 1_000_000_000L) return Float.NaN;
        float sample = framesInWindow * 1e9f / elapsed;
        framesInWindow = 0;
        fpsWindowStart = now;
        return sample;
    }

    private void resetFrameRateWindow(long now, long serial, long generation) {
        fpsWindowStart = now;
        framesInWindow = 0;
        lastRenderedFrameSerial = serial;
        fpsWindowGeneration = generation;
        currentFps = 0;
    }

    /** Must run on the GL thread (use GLSurfaceView.queueEvent). */
    public void release() {
        CustomModeEngine engine = customEngine;
        if (engine != null) engine.release();
        ProjectMJNI.release();
    }

    /** The GPU as its driver names it (GL_RENDERER), empty before the first surface. */
    public String getGlRenderer() {
        String renderer = glRenderer;
        return renderer == null ? "" : renderer;
    }

    public float getCurrentFps() {
        return currentFps;
    }

    public int getSurfaceWidth() {
        return surfaceWidth;
    }

    public int getSurfaceHeight() {
        return surfaceHeight;
    }
}
