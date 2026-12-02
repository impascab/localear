package nl.neerdael.projectm.core.modes.logic;

import nl.neerdael.projectm.core.audio.AudioFeatureTap;
import nl.neerdael.projectm.core.audio.AudioFeatures;

/**
 * xmas-globe ("Snow Globe"): port of exState and globeCam from
 * docs/cleanroom/christmas/indoor/src/template.html.
 * <ul>
 *   <li>exState runs as an online integrator on a 30 Hz grid fed with the live features (the page sampled its
 *   synthetic audio at the grid times); outputs are interpolated between the last two grid states.</li>
 *   <li>GX = (As snow agitation, Sw swirl phase, Fl snow fall phase, F frost),
 *   GY = (s train phase, g gear phase, c smoothed mids, sh globe-shake amount), as the template's audio().</li>
 *   <li>CA/CB from globeCam(modeTime): calm orbit, 128 s view cycle.</li>
 *   <li>Retro Snow Globe (xmas-globe-psx) extras, {@link GlobeFx}. The music presence (XM.x, 0..1: 0 when there is
 *   no audio, it is flagged silent, the energy is below {@link #ENERGY_FLOOR}, or no rhythm onset arrived for 3 s,
 *   {@link MusicPresence}; rises over ~1.5 s, falls over ~3 s) only puts the globe to sleep or wakes it; while awake
 *   each reaction follows its own part of the music, relative to the song ({@link SongRange}):
 *   <ul>
 *     <li>GZ = (light-chase phase in turns, speed from the busy level and the tempo; fire + window glow from the bass only, .15 ember
 *     without music; candle glow from the highs; chase amount 0..1 from the busy level, the lights only breathe
 *     when it is ~0)</li>
 *     <li>XPA/XPB = chimney puff ages in seconds (99 = empty), one per kick onset in 8 slots (n % 8), XSA/XSB =
 *     their strengths 0..1 from the kick's relative bass (a wisp to a big puff)</li>
 *     <li>XQ = (bass thump 0..1 on strong kicks: snow pushed down, lanterns + lamp post pulse; highs 0..1: sparkling
 *     flakes, star shimmer, frost glints; colour mood 0 warm white .. 1 full red/green/gold/blue, from busy;
 *     light level .4..1 from the song-relative volume and busy, soft = dim)</li>
 *     <li>XT = (bass balance 0..1, treble balance 0..1, tone 0 warm .. 1 crisp, volume 0..1 before the auto gain:
 *     moon + room brightness, chimney smoke amount), XS = (shooting-star age in s, 99 = none; its direction seed 0..1;
 *     snowman hat bob 0..1 on snare hits; owl -1..1 on hi-hats: blink, |x|, and head turn direction, sign)</li>
 *     <li>XN = (star, tree lights, roof lights, house windows), XM.y = lanterns + lamp post, XM.w = door wreath:
 *     group levels 0..1. Star and windows come on with the music; tree, roof, wreath and lanterns only when the
 *     busy level passes {@link GlobeFx#BUSY_ON} (off below {@link GlobeFx#BUSY_OFF}); all off without music, on in
 *     the order star, windows, tree, roof, wreath, lanterns and off in reverse. XM.z = night warmth.</li>
 *     <li>GX.x = snow density (intensity: busy, volume, tempo), GX.z fall phase and GX.y swirl (intensity x tempo).</li>
 *   </ul>
 *   Without music all inputs are 0, snowfall slows, the swirl and light chase stop. The old xmas-globe ignores
 *   these (it still gets GY.w, the drop shake, which the PSX globe no longer uses).</li>
 * </ul>
 * Live-audio equivalents of the page's phrase-position formulas: act = busy, energy = energy,
 * breakdown amount = (1 - energy) / 0.75, and the shake runs on
 * every other drop (1st, 3rd, ...), as the page did on odd phrases.
 */
public final class ChristmasLogic extends DefaultLogic {
  private static final double HZ = 30, DT = 1 / HZ;
  private static final int MAX_STEPS_PER_FRAME = 60;
  /** Below this smoothed energy the music counts as off (room noise). */
  static final double ENERGY_FLOOR = 0.05;

  // state indices
  private static final int A = 0, AS = 1, SW = 2, FL = 3, F = 4, S = 5, G = 6, MS = 7, W = 8, BS = 9, SH = 10, N = 11;

  private final double[] prev = new double[N], cur = new double[N];
  private long steps;            // grid states integrated after the initial one
  private double lastDrop = Double.NaN;
  private int drops;
  private double lastKick = Double.NaN, lastHat = Double.NaN, lastStarDrop = Double.NaN;
  private final GlobeFx.In fxIn = new GlobeFx.In();
  private final GlobeFx fx = new GlobeFx();
  private final MusicPresence.Gate gate = new MusicPresence.Gate("globe");

  public ChristmasLogic(float renderScale) {
    super(renderScale);
    cur[MS] = 0.4;
    System.arraycopy(cur, 0, prev, 0, N);
  }

  @Override
  public void update(double modeTime, double dt, AudioFeatures a, UniformSink u) {
    double now = AudioFeatureTap.now();
    setAudio(modeTime, dt, now, a, u);
    double t = Math.max(0.0, modeTime);

    if (a != null && !Double.isNaN(a.drop) && a.drop != lastDrop) { lastDrop = a.drop; drops++; }
    long target = (long) Math.floor(t * HZ);
    if (target - steps > MAX_STEPS_PER_FRAME) steps = target - MAX_STEPS_PER_FRAME;   // stall: skip, don't spin
    while (steps < target) { step(a, now); steps++; }
    double f = Math.min(1, Math.max(0, t * HZ - steps));
    double[] o = new double[N];
    for (int i = 0; i < N; i++) o[i] = prev[i] * (1 - f) + cur[i] * f;
    // the page interpolates between grid k and k+1 at time t; online, k+1 is not known yet, so we lag one step
    u.set4f("GX", (float) o[AS], (float) o[SW], (float) o[FL], (float) o[F]);
    u.set4f("GY", (float) o[S], (float) o[G], (float) o[MS], (float) o[SH]);
    fx.upload(t, f, u);

    double[] c = globeCam(t);
    u.set4f("CA", (float) c[0], (float) c[1], (float) c[2], 0f);
    u.set4f("CB", 0f, (float) c[3], 0f, 0f);
    u.renderScale(renderScale);
  }

  private static double smooth(double a, double b, double x) {
    double u = Math.min(1, Math.max(0, (x - a) / (b - a)));
    return u * u * (3 - 2 * u);
  }

  private static double nz(double v) { return Double.isNaN(v) || Double.isInfinite(v) ? 0 : v; }

  /**
   * Music is playing: audio present, not flagged silent, energy above a small floor, and rhythm onsets keep
   * arriving ({@link MusicPresence}: auto-gain lifts a faint sound above the floor, the onsets stop).
   */
  static boolean musicOn(AudioFeatures a, double now) {
    return MusicPresence.playing(a, now) && nz(a.energy) >= ENERGY_FLOOR;
  }

  /** {@link #musicOn} with the stricter {@link MusicPresence.Gate} (several onsets and a real volume to wake). */
  static boolean musicOn(MusicPresence.Gate g, AudioFeatures a, double now) {
    return g.update(a, now) && nz(a.energy) >= ENERGY_FLOOR;
  }

  private void step(AudioFeatures a, double now) {
    boolean music = musicOn(gate, a, now);
    // without music every audio input is 0 (energy too: the old default of 1 kept everything running)
    double bass = music ? nz(a.bass) : 0, mid = music ? nz(a.mid) : 0;
    double kick = music ? env(now, a.tKick, 7.0) : 0;
    double high = music ? nz(a.high) : 0;
    boolean onset = false;
    if (a != null && !Double.isNaN(a.tKick) && !Double.isInfinite(a.tKick) && a.tKick != lastKick) {
      onset = music && (!Double.isNaN(lastKick) || now - a.tKick < 0.25);   // first kick seen: only if it is fresh
      lastKick = a.tKick;
    }
    double act = music ? nz(a.busy) : 0;
    double energy = music ? nz(a.energy) : 0;
    double dropAge = music && !Double.isNaN(a.drop) ? Math.max(0, now - a.drop) : Double.NaN;
    double brkAmt = Math.min(1, Math.max(0, (1 - energy) / 0.75));

    double hat = music ? env(now, a.tHat, 20.0) : 0;
    boolean hatOnset = false;
    if (a != null && !Double.isNaN(a.tHat) && !Double.isInfinite(a.tHat) && a.tHat != lastHat) {
      hatOnset = music && !Double.isNaN(lastHat);
      lastHat = a.tHat;
    }
    boolean dropNow = false;
    if (a != null && !Double.isNaN(a.drop) && a.drop != lastStarDrop) {
      dropNow = music && !Double.isNaN(lastStarDrop) || (music && now - a.drop < 0.5);
      lastStarDrop = a.drop;
    }
    double[] p = cur;
    double[] n = new double[N];
    n[BS] = p[BS] + (bass - p[BS]) * (1 - Math.exp(-DT / 0.4));
    n[MS] = p[MS] + (mid - p[MS]) * (1 - Math.exp(-DT / 0.5));
    GlobeFx.In in = fxIn.set(music, bass, mid, high, kick, onset, hat, act, energy);
    in.hatOnset = hatOnset;
    in.drop = dropNow;
    in.snare = music ? env(now, a.tSnare, 9.0) : 0;
    in.owl = music ? env(now, a.tHat, 8.0) : 0;
    if (a != null) {
      in.balBass = nz(a.balanceBass); in.balHigh = nz(a.balanceHigh); in.bright = nz(a.brightness);
      in.tempo = nz(a.tempo); in.tempoConf = nz(a.tempoConfidence); in.volume = nz(a.volume);
    }
    fx.step(steps / HZ, in);
    double pr = fx.p;   // music presence: idle (0) = very slow snowfall, no swirl
    // snow density follows the intensity (busy, volume, tempo): a few big lazy flakes .. a blizzard; kicks no
    // longer lift it (strong kicks thump it down instead, XQ.x)
    double aa = GlobeFx.follow(p[A], music ? 0.04 + 0.96 * fx.in : 0, 1.5, 2.5, DT);
    n[A] = aa;
    n[AS] = aa;
    n[SH] = (drops % 2 == 1 && !Double.isNaN(dropAge))
        ? smooth(0, 1.5, dropAge) * Math.exp(-Math.max(dropAge - 1.5, 0) / 4.5) : 0;
    // fall speed: idle almost still; awake, from near-still (calm, slow, soft) to fast (blizzard), scaled by tempo
    n[FL] = p[FL] + DT * fx.fallRate();
    double ft = Math.min(1, Math.max(0, (n[BS] - 0.10) / 0.22));
    n[F] = p[F] + DT * (ft - p[F]) / 5;
    double spd = 0.04 + 0.07 * energy + 0.06 * act;
    n[G] = p[G] + DT * (0.5 + 2.6 * n[BS] + 1.6 * act) * (0.25 + 0.75 * energy);
    n[W] = p[W] + (brkAmt - p[W]) * (1 - Math.exp(-DT / 1.2));
    n[SW] = p[SW] + DT * pr * (0.003 + 0.09 * fx.in * fx.in) * fx.tf;   // swirl: none when calm, a blizzard when intense
    n[S] = p[S] + DT * spd;
    System.arraycopy(cur, 0, prev, 0, N);
    System.arraycopy(n, 0, cur, 0, N);
  }

  /**
   * Retro Snow Globe state, the app twin of template.html exState (globeFx there) and PUFFS. One {@link #step} per 30 Hz
   * grid step; the uploaded values are interpolated between the last two grid states like GX/GY.
   * <p>Music presence p only switches the globe between asleep (real silence, {@link MusicPresence}) and awake. While
   * awake each reaction follows its own part of the music. The analyser evens the band levels out (each to its own
   * peak), so the contrast between songs comes from the band balance, brightness (tone), onset tempo and pre-gain
   * volume ({@link AudioFeatures}); the contrast inside a song from levels relative to the song ({@link SongRange}):
   * <ul>
   *   <li>bass share + relative bass: fire + window glow (fg), puff size per kick, snow thump and lantern / lamp
   *   pulse on strong kicks (th)</li>
   *   <li>treble share + relative highs + hat onsets (hi): sparkling flakes, star, glints, candle flicker (cg)</li>
   *   <li>busy (onset density, bz): light chase amount (en), colour mood, light groups (tree, roof, wreath,
   *   lanterns, with hysteresis); intensity (busy, volume, tempo): snow density from a few big lazy flakes to a
   *   blizzard</li>
   *   <li>tempo: chase, fall and swirl speeds (a slow song moves slowly even when loud)</li>
   *   <li>tone (brightness): warm amber/red palette for mellow songs, crisp cool white/blue for bright ones</li>
   *   <li>volume: moon + room brightness and chimney smoke amount; with the song-relative energy and busy the
   *   overall light level (dim)</li>
   *   <li>big moments (a sudden treble jump or a drop, at most every {@link #STAR_GAP} s): a shooting star;
   *   snare hits bob the snowman's hat, hi-hats make the owl blink and turn its head a little</li>
   * </ul>
   */
  static final class GlobeFx {
    static final int PUFFS = 8;
    static final float NO_PUFF = 99f;
    /** Light groups. STAR and WINDOWS come on with the music; TREE, ROOF, WREATH and LANTERNS need busier music. */
    static final int STAR = 0, TREE = 1, ROOF = 2, WINDOWS = 3, LANTERNS = 4, WREATH = 5;
    /** Presence at which each group starts to come on (order: star, windows, tree, roof, wreath, lanterns). */
    private static final double[] STAGE_AT = {0.03, 0.22, 0.45, 0.12, 0.58, 0.5};
    static final double STAGE_WIDTH = 0.2;
    /** Busy level at which TREE, ROOF, WREATH, LANTERNS switch on, and below which they switch off (hysteresis). */
    static final double[] BUSY_ON = {0.12, 0.28, 0.45, 0.62}, BUSY_OFF = {0.07, 0.20, 0.36, 0.52};
    /** Seconds between shooting stars at least. */
    static final double STAR_GAP = 8.0;

    /** One grid step's input. Fields left at their defaults read as a neutral song (unknown tempo and volume). */
    static final class In {
      boolean music, onset, drop, hatOnset;
      double bass, mid, high, kick, hat, snare, owl, act, energy;
      double balBass = 0.55, balHigh = 0.1, bright = 0.3, tempo, tempoConf, volume = -1;

      In set(boolean music, double bass, double mid, double high, double kick, boolean onset, double hat, double act,
          double energy) {
        this.music = music; this.bass = bass; this.mid = mid; this.high = high; this.kick = kick; this.onset = onset;
        this.hat = hat; this.act = act; this.energy = energy;
        return this;
      }
    }

    // grid state (current); p = music presence, ch = chase phase (turns), fg = fire, cg = candles, en = chase amount,
    // th = bass thump, hi = highs, mood = colour mood, dim = light level, bz = busy level, lv = busy group levels,
    // bn / tn = bass / treble balance 0..1, tone 0 warm .. 1 crisp, vol = volume, tf = tempo factor (1 = 120 BPM),
    // in = intensity (snow), hb = hat bob, ow = owl (signed: turn direction)
    double ch, fg = 0.15, cg, en, p, th, hi, mood, dim = 0.6, bz, bn = 0.5, tn = 0.3, tone = 0.4, vol, tf = 1, in,
        hb, ow;
    final double[] lv = new double[4];
    final boolean[] on = new boolean[4];
    // previous grid state
    double pch, pfg = 0.15, pcg, pen, pp, pth, phi, pmood, pdim = 0.6, pbn = 0.5, ptn = 0.3, ptone = 0.4, pvol, phb,
        pow;
    final double[] plv = new double[4];
    // smoothed inputs, song ranges, kick hit envelope, slow highs (crash detection), owl turn direction
    double sb, sh, se, sa, hit, hs2, owlDir = 1;
    final SongRange rBass = new SongRange(0.5), rHigh = new SongRange(), rEnergy = new SongRange(0.6),
        rAct = new SongRange();
    final double[] birth = new double[PUFFS], strength = new double[PUFFS];
    long puffs;                                  // puffs released so far (next slot = puffs % 8)
    double starBirth = Double.NaN, starSeed;
    long stars;

    GlobeFx() { java.util.Arrays.fill(birth, Double.NaN); }

    /** Presence gate 0..1 of a group (rises over p in [at, at + width]; p rises with 1.5 s). */
    static double stage(double p, int group) {
      return smooth(STAGE_AT[group], STAGE_AT[group] + STAGE_WIDTH, p);
    }

    /** Night warmth 0..1: the scene is a darker cool blue without music and warms up with it. */
    static double warmth(double p) { return smooth(0.05, 0.85, p); }

    /** Envelope follower with separate rise / fall time constants (s). */
    static double follow(double p, double target, double up, double down, double dt) {
      return p + (target - p) * (1 - Math.exp(-dt / (target > p ? up : down)));
    }

    private static double clamp01(double v) { return v < 0 ? 0 : v > 1 ? 1 : v; }

    /** Busy level 0..1 from the smoothed onset density: mostly absolute, partly relative to the song. */
    static double busyLevel(double act, double relAct) {
      return clamp01(0.6 * Math.min(1, act / 0.7) + 0.4 * relAct);
    }

    /** Bass / treble balance 0..1 from the analyser's shares (typical music: bass ~.55, treble ~.1). */
    static double bassBalance(double share) { return smooth(0.35, 0.75, share); }
    static double trebleBalance(double share) { return smooth(0.04, 0.22, share); }
    /** Tone 0 (mellow, dark) .. 1 (bright) from the spectral centroid. */
    static double toneOf(double brightness) { return smooth(0.18, 0.42, brightness); }

    /** Compatibility step (neutral balance / tone, unknown tempo and volume): see {@link #step(double, In)}. */
    void step(double tGrid, boolean music, double bass, double mid, double high, double kick, boolean onset,
        double hat, double act, double energy) {
      step(tGrid, new In().set(music, bass, mid, high, kick, onset, hat, act, energy));
    }

    /**
     * One grid step at grid time tGrid (s). Without music all level inputs should be 0: a steady low ember (fg .15),
     * the chase stands still, no puffs or shooting stars; the song ranges are frozen so the silence does not widen
     * them, and balance, tone and volume are held.
     */
    void step(double tGrid, In x) {
      boolean music = x.music;
      pch = ch; pfg = fg; pcg = cg; pen = en; pp = p; pth = th; phi = hi; pmood = mood; pdim = dim;
      pbn = bn; ptn = tn; ptone = tone; pvol = vol; phb = hb; pow = ow;
      System.arraycopy(lv, 0, plv, 0, lv.length);
      p = follow(p, music ? 1 : 0, 1.5, 3.0, DT);
      sb = follow(sb, x.bass, 0.05, 0.3, DT);
      sh = follow(sh, x.high, 0.05, 0.3, DT);
      se = follow(se, x.energy, 1.5, 1.5, DT);
      sa = follow(sa, x.act, 1.0, 1.0, DT);
      double rb = 0, rbi = 0, rh = 0, re = 0, ra = 0;
      if (music) {
        rb = rBass.step(sb, DT); rbi = rBass.map(x.bass);
        rh = rHigh.step(sh, DT); re = rEnergy.step(se, DT); ra = rAct.step(sa, DT);
        bn = follow(bn, bassBalance(x.balBass), 1.0, 1.0, DT);
        tn = follow(tn, trebleBalance(x.balHigh), 1.0, 1.0, DT);
        tone = follow(tone, toneOf(x.bright), 2.0, 2.0, DT);
        vol = follow(vol, x.volume >= 0 ? x.volume : se, 1.0, 2.0, DT);
      } else {
        vol = follow(vol, 0, 1.0, 3.0, DT);
      }
      // busy level and the busy light groups (hysteresis)
      bz = follow(bz, music ? busyLevel(sa, ra) : 0, 1.5, 2.5, DT);
      for (int i = 0; i < lv.length; i++) {
        if (!on[i] && bz >= BUSY_ON[i]) on[i] = true;
        else if (on[i] && bz < BUSY_OFF[i]) on[i] = false;
        lv[i] = follow(lv[i], on[i] ? 1 : 0, 0.6, 1.2, DT);
      }
      // tempo factor (1 = 120 BPM): the onset tempo when known, else a guess from the busy level
      double tTarget = x.tempo > 0 && x.tempoConf > 0.3 ? Math.min(1.5, Math.max(0.55, x.tempo / 120)) : 0.75 + 0.4 * bz;
      tf = follow(tf, music ? tTarget : tf, 2.0, 2.0, DT);
      double tempoN = smooth(0.6, 1.35, tf);
      in = follow(in, music ? clamp01(0.5 * bz + 0.3 * vol + 0.2 * tempoN) : 0, 1.5, 2.5, DT);
      // bass: fire glow, thump on strong kicks (also the lantern pulse); bigger range with the bass balance
      double bassAmt = 0.5 * bn + 0.5 * rb;
      fg = follow(fg, 0.15 + p * (-0.07 + 1.35 * bassAmt + 0.35 * x.kick * rbi * bn), 0.08, 0.45, DT);
      hit *= Math.exp(-DT / 0.25);
      if (x.onset && music) hit = Math.max(hit, smooth(0.45, 0.95, rbi) * smooth(0.1, 0.55, bn));
      th = follow(th, hit, 0.04, 0.3, DT);
      // highs: treble balance x (level relative to the song + every hat onset)
      hi = follow(hi, music ? clamp01((0.3 + 0.7 * tn) * (0.6 * Math.pow(rh, 1.5) + 0.65 * x.hat)) : 0, 0.04, 0.35, DT);
      cg = follow(cg, p * (0.1 + 1.2 * hi), 0.1, 0.5, DT);
      // busy: chase amount and speed (with the tempo), colour mood; volume + busy: light level (held while asleep)
      en = follow(en, p * smooth(0.1, 0.5, bz), 1.0, 1.0, DT);
      if (music) {
        mood = follow(mood, smooth(0.2, 0.65, 0.7 * bz + 0.3 * in), 3.0, 3.0, DT);
        dim = follow(dim, 0.2 + 0.8 * (0.4 * re + 0.3 * bz + 0.3 * vol), 2.0, 2.0, DT);
      }
      ch += DT * p * (0.01 + 0.3 * bz + 1.1 * bz * bz) * Math.pow(tf, 1.3) * (0.5 + 0.5 * dim);
      if (x.onset && music) {
        int k = (int) (puffs % PUFFS);
        birth[k] = tGrid;
        strength[k] = clamp01((0.08 + 0.92 * Math.pow(rbi, 1.2)) * (0.35 + 0.65 * bn));
        puffs++;
      }
      // big moments: a sudden treble jump (cymbal crash) or a drop -> a shooting star, at most every STAR_GAP s
      hs2 = follow(hs2, x.high, 1.5, 1.5, DT);
      boolean crash = music && p > 0.9 && x.high - hs2 > 0.5 && rh > 0.8;   // (not the music starting)
      if (music && (crash || x.drop) && (Double.isNaN(starBirth) || tGrid - starBirth >= STAR_GAP)) {
        starBirth = tGrid;
        stars++;
        starSeed = (stars * 0.618034) % 1.0;
      }
      // snowman's hat bobs on snare hits, the owl blinks and turns a little on hi-hats
      hb = follow(hb, music ? x.snare : 0, 0.03, 0.15, DT);
      if (x.hatOnset && music) owlDir = -owlDir;
      ow = follow(ow, music ? owlDir * x.owl : 0, 0.04, 0.2, DT);
    }

    /** Snow fall speed (fall phase per s): idle almost still; from near-still to a blizzard, scaled by the tempo. */
    double fallRate() {
      return 0.004 + p * (0.008 + 0.11 * Math.pow(in, 1.3)) * tf * (0.6 + 0.4 * dim);
    }

    /** Level 0..1 of a light group at presence p, busy group levels b (TREE, ROOF, WREATH, LANTERNS). */
    static double level(int group, double p, double[] b) {
      double s = stage(p, group);
      if (group == TREE) return s * b[0];
      if (group == ROOF) return s * b[1];
      if (group == WREATH) return s * b[2];
      if (group == LANTERNS) return s * b[3];
      return s;
    }

    /** Puff age (s) in slot k at time t; NO_PUFF when the slot is empty or not born yet. */
    float age(int k, double t) {
      double b = birth[k];
      return Double.isNaN(b) || t < b ? NO_PUFF : (float) (t - b);
    }

    /** Shooting-star age (s) at time t; NO_PUFF when there was none in the last 3 s. */
    float starAge(double t) {
      return Double.isNaN(starBirth) || t < starBirth || t - starBirth > 3 ? NO_PUFF : (float) (t - starBirth);
    }

    private static float mix(double a, double b, double f) { return (float) (a + (b - a) * f); }

    void upload(double t, double f, UniformSink u) {
      u.set4f("GZ", mix(pch, ch, f), mix(pfg, fg, f), mix(pcg, cg, f), mix(pen, en, f));
      u.set4f("XPA", age(0, t), age(1, t), age(2, t), age(3, t));
      u.set4f("XPB", age(4, t), age(5, t), age(6, t), age(7, t));
      u.set4f("XSA", (float) strength[0], (float) strength[1], (float) strength[2], (float) strength[3]);
      u.set4f("XSB", (float) strength[4], (float) strength[5], (float) strength[6], (float) strength[7]);
      double pi = pp + (p - pp) * f;
      double[] b = new double[lv.length];
      for (int i = 0; i < b.length; i++) b[i] = mix(plv[i], lv[i], f);
      u.set4f("XM", (float) pi, (float) level(LANTERNS, pi, b), (float) warmth(pi), (float) level(WREATH, pi, b));
      u.set4f("XN", (float) level(STAR, pi, b), (float) level(TREE, pi, b), (float) level(ROOF, pi, b),
          (float) level(WINDOWS, pi, b));
      u.set4f("XQ", mix(pth, th, f), mix(phi, hi, f), mix(pmood, mood, f), mix(pdim, dim, f));
      u.set4f("XT", mix(pbn, bn, f), mix(ptn, tn, f), mix(ptone, tone, f), mix(pvol, vol, f));
      u.set4f("XS", starAge(t), (float) starSeed, mix(phb, hb, f), mix(pow, ow, f));
    }
  }

  // [time, radius, height, target height]
  private static final double[][] GK = {
      {0, 4.3, 0.9, 0.1}, {22, 4.3, 0.9, 0.1}, {36, 2.7, 0.35, -0.1}, {52, 2.8, 0.4, -0.1}, {66, 17.5, 3.2, -0.9},
      {88, 17.5, 3.8, -0.9}, {102, 3.9, -0.35, -0.1}, {114, 4.0, -0.3, -0.1}, {128, 4.3, 0.9, 0.1}};

  /** (x, y, z, target y). */
  static double[] globeCam(double t) {
    double u = ((t % 128) + 128) % 128;
    int i = 0;
    while (i < GK.length - 2 && GK[i + 1][0] <= u) i++;
    double[] a = GK[i], b = GK[i + 1];
    double f = smooth(a[0], b[0], u);
    double r = a[1] + (b[1] - a[1]) * f, y = a[2] + (b[2] - a[2]) * f, ty = a[3] + (b[3] - a[3]) * f;
    double ph = 0.9 + t * 2 * Math.PI / 90;
    return new double[] {r * Math.cos(ph), y, r * Math.sin(ph), ty};
  }
}
