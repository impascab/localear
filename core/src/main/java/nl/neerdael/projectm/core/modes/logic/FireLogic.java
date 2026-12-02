package nl.neerdael.projectm.core.modes.logic;

import nl.neerdael.projectm.core.audio.AudioFeatureTap;
import nl.neerdael.projectm.core.audio.AudioFeatures;

/**
 * cozy-fire ("Cozy Fire"): the shared audio uniforms plus a music presence for the quiet look.
 * <ul>
 *   <li>XM.x = music presence 0..1: rises over ~1.5 s while music plays, falls over ~3 s otherwise. Music plays when
 *   the audio is present, not flagged silent, above {@link ChristmasLogic#ENERGY_FLOOR}, AND rhythm hits (kick, snare
 *   or hat onsets) keep arriving ({@link MusicPresence}, the last one less than 3 s ago). The band levels are adaptively
 *   normalised, so a faint pad after the music stops is scaled back up within ~10 s and would keep the energy above
 *   the floor; the onsets stop at once.</li>
 *   <li>GZ.w = slow light energy 0..1 (1 s smoothing of presence x (energy, busy, 0.5 s bass)): the room glow swell
 *   and the bulb colours. GZ.xyz and XM.yzw are 0.</li>
 * </ul>
 * The page twin (docs/cleanroom/christmas/indoor/src/template.html) uses exState's P and EN: its synthetic track always
 * has hits unless it is silent (&silence=a-b), so there the two definitions agree.
 */
public final class FireLogic extends DefaultLogic {
  double p, en;
  private final MusicPresence.Gate gate = new MusicPresence.Gate("fire");

  public FireLogic(float renderScale) { super(renderScale); }


  @Override
  public void update(double modeTime, double dt, AudioFeatures a, UniformSink u) {
    double now = AudioFeatureTap.now();
    setAudio(modeTime, dt, now, a, u);
    double d = dt > 0 && !Double.isInfinite(dt) ? Math.min(dt, 0.25) : 0;
    boolean on = ChristmasLogic.musicOn(gate, a, now);
    p = MusicPresence.step(p, on, d);
    double target = on ? p * Math.min(1, 0.45 * fin(a.energy) + 0.35 * fin(a.busy) + 0.6 * fin(a.bass05)) : 0;
    en = MusicPresence.follow(en, target, 1.0, 1.0, d);
    u.set4f("XM", (float) p, 0f, 0f, 0f);
    u.set4f("GZ", 0f, 0f, 0f, (float) en);
    u.renderScale(renderScale);
  }
}
