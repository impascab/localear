package nl.neerdael.projectm.core.modes.logic;

/**
 * Song-relative level of one signal: a slow min/max follower over roughly the last {@link #WINDOW} seconds that maps
 * a value to 0..1 inside the song's own recent range. The analyser's automatic gain lifts every song (and the mic's
 * gain every room) to about the same absolute level, so the absolute values cannot tell a quiet verse from a loud
 * chorus; the position inside the recent range can.
 * <ul>
 *   <li>New highs / lows are taken over quickly ({@link #ATTACK}), and the edges relax back towards the signal over
 *   {@link #WINDOW} s, so the range forgets an old loud part after about 20 s.</li>
 *   <li>The range counts as at least minSpan ({@link #MIN_SPAN}) wide, anchored at its top: a steady loud signal maps to ~1,
 *   and a steady near-silent one (top below the span) is not stretched to full but stays at x / minSpan.</li>
 * </ul>
 * Pure and deterministic (one {@link #step} per grid step). Page twin: songRange() in
 * docs/cleanroom/christmas/indoor/src/template.html.
 */
public final class SongRange {
  /** Seconds over which the min / max edges relax towards the signal. */
  public static final double WINDOW = 20.0;
  /** Seconds to take over a new high or low. */
  public static final double ATTACK = 0.3;
  /** Default smallest range width (the input levels are 0..~1.2). */
  public static final double MIN_SPAN = 0.3;

  private final double minSpan;
  private double lo = Double.NaN, hi = Double.NaN;

  public SongRange() { this(MIN_SPAN); }

  /** minSpan = smallest range width: larger keeps more of the absolute level (a steady x maps to ~x / minSpan). */
  public SongRange(double minSpan) { this.minSpan = minSpan > 0 ? minSpan : MIN_SPAN; }

  public double lo() { return lo; }
  public double hi() { return hi; }

  /** Follows x for dt seconds and returns its relative level {@link #map}(x). NaN / infinite x count as 0. */
  public double step(double x, double dt) {
    if (Double.isNaN(x) || Double.isInfinite(x)) x = 0;
    if (Double.isNaN(lo)) { lo = x; hi = x; return map(x); }
    double fast = 1 - Math.exp(-dt / ATTACK), slow = 1 - Math.exp(-dt / WINDOW);
    hi += (x - hi) * (x > hi ? fast : slow);
    lo += (x - lo) * (x < lo ? fast : slow);
    return map(x);
  }

  /** Relative level 0..1 of x in the current range (0 before the first step). */
  public double map(double x) {
    if (Double.isNaN(hi) || Double.isNaN(x)) return 0;
    double span = Math.max(hi - lo, minSpan);
    double base = Math.max(0, hi - span);
    double v = (x - base) / Math.max(hi - base, minSpan);
    return v < 0 ? 0 : v > 1 ? 1 : v;
  }
}
