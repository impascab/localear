package nl.neerdael.projectm.core.modes.logic;

import nl.neerdael.projectm.core.audio.AudioFeatures;

/**
 * Shared "is music playing" test for the styles with a quiet look (Retro Snow Globe and Cozy Fire through
 * {@link ChristmasLogic#musicOn}, {@link FireLogic}, {@link ValleyLogic}).
 * <p>The band levels and the energy are adaptively normalised (the envelopes decay over ~10 s), so a faint sound
 * after the music stops (a pad, room noise with Auto mic sensitivity) is scaled back up and keeps the energy above
 * any small floor. Rhythm onsets stop at once, so music counts as present only while the audio is not flagged
 * silent AND kick, snare or hat onsets keep arriving (the last one less than {@link #HIT_WINDOW} s ago).
 * The styles keep their own ramps on top (typically rise ~1.5 s, fall ~3 s: {@link #follow}).
 * Page twins: template.html exState (christmas) and preview/index.html mood() (Valley) track the last hit the same way.
 */
public final class MusicPresence {
  private MusicPresence() {}

  /** Seconds after the last rhythm onset during which the music still counts as playing. */
  public static final double HIT_WINDOW = 3.0;
  /** Default ramp time constants (s). */
  public static final double RISE = 1.5, FALL = 3.0;

  private static boolean fin(double v) { return !Double.isNaN(v) && !Double.isInfinite(v); }

  /** Monotonic seconds of the last kick, snare or hat onset; NaN if none. */
  public static double lastHit(AudioFeatures a) {
    if (a == null) return Double.NaN;
    double t = Double.NaN;
    for (double x : new double[] {a.tKick, a.tSnare, a.tHat}) if (fin(x) && (Double.isNaN(t) || x > t)) t = x;
    return t;
  }

  /** A rhythm onset arrived less than {@link #HIT_WINDOW} s before now (same clock as the onset times). */
  public static boolean rhythm(AudioFeatures a, double now) {
    double t = lastHit(a);
    return fin(t) && now - t < HIT_WINDOW;
  }

  /** Music is playing: audio present, not flagged silent, and rhythm onsets keep arriving. */
  public static boolean playing(AudioFeatures a, double now) {
    return a != null && !a.silent && rhythm(a, now);
  }

  /**
   * Stateful "is music playing" test, stricter than {@link #playing}: room noise lifted by the auto gain gives a
   * stray onset now and then, so waking needs {@link #WAKE_HITS} rhythm onsets within {@link #HIT_WINDOW} s and the
   * pre-gain volume at least {@link #WAKE_VOL} over the room's noise floor. Once awake it stays awake with one onset
   * in the window and {@link #KEEP_VOL}, so a quiet bridge does not switch it off. An unknown volume (negative: test
   * feeds, an analyzer without it) does not hold it back.
   */
  public static final class Gate {
    public static final int WAKE_HITS = 3;
    public static final double WAKE_VOL = 0.2, KEEP_VOL = 0.1;   // 10 / 8 dB over the room's noise floor (pre-gain)
    private final double[] hits = new double[16];
    private int head, count;
    private double seenKick = Double.NaN, seenSnare = Double.NaN, seenHat = Double.NaN;
    private boolean awake;
    /** @param name which style uses it (kept for readability at the call sites) */
    public Gate(String name) { }

    private void note(double t) {
      if (!fin(t)) return;
      hits[head] = t;
      head = (head + 1) % hits.length;
      if (count < hits.length) count++;
    }

    /** Onsets less than {@link #HIT_WINDOW} s before now. */
    int recent(double now) {
      int c = 0;
      for (int i = 0; i < count; i++) {
        double t = hits[i];
        if (now - t < HIT_WINDOW && t <= now + 0.05) c++;
      }
      return c;
    }

    public boolean awake() { return awake; }

    /** One check per frame (or grid step); returns whether music counts as playing. */
    public boolean update(AudioFeatures a, double now) {
      if (a == null) {
        awake = false;
        return false;
      }
      if (fin(a.tKick) && a.tKick != seenKick) { seenKick = a.tKick; note(a.tKick); }
      if (fin(a.tSnare) && a.tSnare != seenSnare) { seenSnare = a.tSnare; note(a.tSnare); }
      if (fin(a.tHat) && a.tHat != seenHat) { seenHat = a.tHat; note(a.tHat); }
      int c = recent(now);
      double v = a.volume;
      boolean loud = !(v >= 0) || v >= (awake ? KEEP_VOL : WAKE_VOL);
      awake = !a.silent && loud && c >= (awake ? 1 : WAKE_HITS);
      return awake;
    }
  }

  /** Envelope follower with separate rise / fall time constants (s). */
  public static double follow(double p, double target, double up, double down, double dt) {
    return p + (target - p) * (1 - Math.exp(-dt / (target > p ? up : down)));
  }

  /** One presence step with the default ramps: towards 1 while playing, else towards 0. */
  public static double step(double p, boolean playing, double dt) {
    return follow(p, playing ? 1 : 0, RISE, FALL, dt);
  }
}
