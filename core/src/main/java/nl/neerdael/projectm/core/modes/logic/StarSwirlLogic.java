package nl.neerdael.projectm.core.modes.logic;

import nl.neerdael.projectm.core.audio.AudioFeatureTap;
import nl.neerdael.projectm.core.audio.AudioFeatures;

/**
 * xbox-stars ("Star Swirl"): port of SW from docs/cleanroom/preview/index.html. Integrates the star field's
 * travel (LA.x) and swirl angle (LA.y) so their speed follows the music without jumps:
 * travel' = .09 (.7 + .45 energy + 2.2 kick), swirl' = .12 (.75 + .5 energy + .6 bass), with kick =
 * exp(-age*7) since the last kick onset. Without audio the energy counts as 1 (as AX.y does).
 * Also the per-frame colours: LB = (core/halo tint hsv(driftHue(.6,.29),.4,1), big moment amount),
 * LC = (burst colour hsv(hue+.4,.6,1), 0); big moment = AX.z with a .6 s eased attack.
 */
public final class StarSwirlLogic extends DefaultLogic {
  private double travel, swirl, lastTime = Double.NaN;

  public StarSwirlLogic(float renderScale) { super(renderScale); }

  @Override
  public void update(double modeTime, double dt, AudioFeatures a, UniformSink u) {
    double now = AudioFeatureTap.now();
    setAudio(modeTime, dt, now, a, u);
    double step = Double.isNaN(lastTime) ? 0 : Math.max(0, Math.min(0.1, modeTime - lastTime));
    lastTime = modeTime;
    double energy = a == null ? 1 : fin(a.energy);
    double kick = a == null ? 0 : env(now, a.tKick, 7.0);
    double bass = a == null ? 0 : fin(a.bass);
    advance(step, energy, kick, bass);
    // wrapped for float precision: travel is used as fract(), swirl in rot() and cos(... + 1.3 swirl)
    u.set4f("LA", (float) (travel % 64.0), (float) (swirl % (20 * Math.PI)), 0f, 0f);
    double big = a == null ? 0 : env(now, a.drop, 0.5);
    float[] col = colours(a == null ? modeTime : fin(a.musicClock), big);
    u.set4f("LB", col[0], col[1], col[2], col[3]);
    u.set4f("LC", col[4], col[5], col[6], 0f);
    u.renderScale(renderScale);
  }

  /** integrates dt seconds at the given energy / kick envelope / bass. */
  void advance(double dt, double energy, double kick, double bass) {
    travel += .09 * (.7 + .45 * energy + 2.2 * kick) * dt;
    swirl += .12 * (.75 + .5 * energy + .6 * bass) * dt;
  }

  /** LB.rgba, LC.rgb from the music clock and the drop envelope AX.z (same as the page's SW.cam). */
  static float[] colours(double mc, double big) {
    double c = mc / 120, k = c - Math.floor(c);
    double hb = .6 + .29 * (Math.floor(c) + k * k * (3 - 2 * k));
    hb -= Math.floor(hb);
    double bg = big * ValleyLogic.smooth(0, .6, -2 * Math.log(Math.max(big, 1e-4)));
    double[] t = ValleyLogic.hsv(hb, .4, 1), b = ValleyLogic.hsv(hb + .4 - Math.floor(hb + .4), .6, 1);
    return new float[] {(float) t[0], (float) t[1], (float) t[2], (float) bg, (float) b[0], (float) b[1], (float) b[2]};
  }

  double travel() { return travel; }

  double swirl() { return swirl; }
}
