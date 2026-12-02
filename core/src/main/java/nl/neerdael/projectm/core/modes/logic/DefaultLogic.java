package nl.neerdael.projectm.core.modes.logic;

import nl.neerdael.projectm.core.audio.AudioFeatureTap;
import nl.neerdael.projectm.core.audio.AudioFeatures;

/**
 * Shared audio uniforms, mirroring setU()/audio() of the preview harness:
 * T, FS, B, M, H, K, S, HT, BEAT, EV, AX, AY, MC (W and SP arrays are uploaded by the engine).
 * <ul>
 *   <li>K/S/HT = exp(-age*7 / *9 / *20) since the last kick/snare/hat onset (0 if none)</li>
 *   <li>EV = (seconds in bar, bar index, phrase index, breakdown riser)</li>
 *   <li>AX = (busy 0..1, energy, drop envelope exp(-age*0.5), integrated busy seconds)</li>
 *   <li>AY = (smoothed bass, smoothed highs, seconds into phrase, busy flag)</li>
 *   <li>FS = dt*60 (frame step for the frame-rate independent feedback passes; 1 at 60 fps)</li>
 * </ul>
 * Also reports the manifest render scale every frame.
 */
public class DefaultLogic implements ModeLogic {
  protected final float renderScale;

  public DefaultLogic(float renderScale) {
    this.renderScale = renderScale > 0f && renderScale <= 1f ? renderScale : 1f;
  }

  public DefaultLogic() { this(1f); }

  @Override
  public void update(double modeTime, double dt, AudioFeatures a, UniformSink u) {
    double now = AudioFeatureTap.now();
    setAudio(modeTime, dt, now, a, u);
    u.renderScale(renderScale);
  }

  /** Exponential onset envelope exp(-(now - t)*rate); 0 for NaN/infinite onset times. */
  static double env(double now, double t, double rate) {
    if (Double.isNaN(t) || Double.isInfinite(t)) return 0.0;
    double v = Math.exp(-Math.max(0.0, now - t) * rate);
    return Double.isNaN(v) ? 0.0 : v;
  }

  static float fin(double v) {
    return Double.isNaN(v) || Double.isInfinite(v) ? 0f : (float) v;
  }

  /** frame step dt*60, clamped to [0.25, 4]; 1 when dt is unknown. */
  static float frameStep(double dt) {
    if (!(dt > 0.0) || Double.isInfinite(dt)) return 1f;
    return (float) Math.max(0.25, Math.min(4.0, dt * 60.0));
  }

  protected void setAudio(double modeTime, double dt, double now, AudioFeatures a, UniformSink u) {
    u.set1f("T", (float) modeTime);
    u.set1f("FS", frameStep(dt));
    if (a == null) {
      u.set1f("B", 0f); u.set1f("M", 0f); u.set1f("H", 0f);
      u.set1f("K", 0f); u.set1f("S", 0f); u.set1f("HT", 0f); u.set1f("BEAT", 0f);
      u.set4f("EV", 0f, 0f, 0f, 0f);
      u.set4f("AX", 0f, 1f, 0f, 0f);
      u.set4f("AY", 0f, 0f, 0f, 0f);
      u.set1f("MC", (float) modeTime);
      return;
    }
    u.set1f("B", fin(a.bass));
    u.set1f("M", fin(a.mid));
    u.set1f("H", fin(a.high));
    u.set1f("K", (float) env(now, a.tKick, 7.0));
    u.set1f("S", (float) env(now, a.tSnare, 9.0));
    u.set1f("HT", (float) env(now, a.tHat, 20.0));
    u.set1f("BEAT", fin(a.beat));
    u.set4f("EV", fin(a.barTime), (float) a.bar, (float) a.phrase, fin(a.riser));
    u.set4f("AX", fin(a.busy), fin(a.energy), (float) env(now, a.drop, 0.5), fin(a.busyInt));
    u.set4f("AY", fin(a.bass05), fin(a.high05), fin(a.phrasePos), a.busy >= 0.5f ? 1f : 0f);
    u.set1f("MC", fin(a.musicClock));
  }
}
