package nl.neerdael.projectm.core.modes.logic;

import nl.neerdael.projectm.core.audio.AudioFeatureTap;
import nl.neerdael.projectm.core.audio.AudioFeatures;

/**
 * ps3-valley ("Valley"): port of VC from docs/cleanroom/preview/index.html. A deterministic flight over the
 * valley terrain, integrated on a 30 Hz grid from modeTime 0 (the terrain function is mirrored from the
 * shader so the camera can look ahead and keep clearance). 64 s cycle: high cruise over the central
 * mountain line (0-20 s), dive (20-27 s), low pass through the valleys (27-52 s), climb back (52-59 s).
 * Sets CA (position + roll) and CB (forward + high amount). The flight runs on its own phase (seconds of
 * flight), integrated per frame at {@link #flightRate}: slower in silence, faster with energy, never backwards.
 *
 * <p>Music presence P ({@link #presence}: 0 when silent, without rhythm onsets for 3 s ({@link MusicPresence}) or at very low energy, rises in ~1.5 s, falls in ~3 s)
 * drives the mood, mirrored from the page: CM = (P, terrain height scale .3 + .7 P, wave phase, wave
 * amplitude .22 P (.4 + .6 bass)); the tint (CT.rgb) fades toward a grey-blue dusk by 1 - P; the shader adds
 * mist and less light in silence.
 *
 * <p>Music peaks: a pool of 8 peaks beside (never on) the upcoming flight path (same as the page's VC pool).
 * Each is placed beside the point the camera reaches LEAD s later (the first 8 over 1.5..11 s, recycled
 * ones 11 s ahead once the camera has passed them); its height follows the music:
 * target = A * P * on * drive * (1 + .5 big),
 * on = how many peaks the loudness allows (each slot has a rank), drive = .3 + 1.1 smoothed bass + .25 kick
 * for peaks, .25 + .8 smoothed mids + .6 smoothed highs for the wider, lower ridges (every third slot). Heights
 * rise fast (.3 s) and sink slowly (1.5 s). Peaks are placed by flight phase. VP0..VP7 = (x, z, height,
 * radius), CT.w = the heights' sum. No light effects: the light stays steady, only the tint drifts. Only a short window of camera states (a ring) is kept.
 */
public final class ValleyLogic extends DefaultLogic {
  private static final int HZ = 30;
  private static final double DT = 1.0 / HZ;
  static final double CYC = 64;
  static final int NP = 8;
  static final double LEAD0 = 1.5, LEAD_SP = 1.35, LEAD_NEW = 11;
  private static final int CAP = 512;            // ring size: covers [t, t + 11 s ahead + 1.7 s] with margin

  private final double[] rx = new double[CAP], rvx = new double[CAP], ry = new double[CAP], rvy = new double[CAP],
      rz = new double[CAP], rroll = new double[CAP];
  private long count;                            // number of states integrated so far
  private final MusicPresence.Gate gate = new MusicPresence.Gate("valley");

  // music peaks: x, z, radius, A, rank, ridge, height, glow
  final Peak[] peaks = new Peak[NP];
  private int nextK;
  private double midS, highS, lastT = Double.NaN;
  double pres, phase, wavePhase;                  // music presence, flight phase (s of flight), wave phase

  static final class Peak {
    int k;
    double x, z, r, amp, rank, h;
    boolean ridge;
  }

  public ValleyLogic(float renderScale) {
    super(renderScale);
  }

  @Override
  public void update(double modeTime, double dt, AudioFeatures a, UniformSink u) {
    double now = AudioFeatureTap.now();
    setAudio(modeTime, dt, now, a, u);
    double t = Math.max(0.0, modeTime);
    double step = Double.isNaN(lastT) ? 0 : Math.max(0, Math.min(0.1, t - lastT));
    lastT = t;
    double kick = a == null ? 0 : env(now, a.tKick, 7.0);
    double energy = a == null ? 0 : fin(a.energy);
    double big = a == null ? 0 : env(now, a.drop, 0.5);
    double bass05 = a == null ? 0 : fin(a.bass05);
    double mc = a == null ? modeTime : fin(a.musicClock);
    boolean silent = !gate.update(a, now);   // silent flag, or no rhythm onsets for 3 s (auto-gain lifts faint sound)
    pres = presence(pres, silent, energy, step);
    phase += step * flightRate(pres, energy);
    midS += ((a == null ? 0 : fin(a.mid)) - midS) * (1 - Math.exp(-step / .25));
    highS += ((a == null ? 0 : fin(a.high)) - highS) * (1 - Math.exp(-step / .25));
    wavePhase += step * (.5 + 1.2 * bass05);
    double waveAmp = .22 * pres * (.4 + .6 * Math.min(1, bass05));
    at(phase + LEAD_NEW);   // keep the flight integrated 11 s ahead (a frame or so per frame): placing never stalls
    double[] c = cam(phase);
    u.set4f("CA", (float) c[0], (float) c[1], (float) c[2], (float) c[3]);
    u.set4f("CB", (float) c[4], (float) c[5], (float) c[6], (float) c[7]);
    float[] f = frame(c, mc, pres);
    u.set4f("CX", f[0], f[1], f[2], f[3]);
    u.set4f("CY", f[4], f[5], f[6], f[7]);
    double bg = big * smooth(0, .6, -2 * Math.log(Math.max(big, 1e-4)));
    double sum = poolStep(phase, step, c[2], pres, bass05, midS, highS, kick, bg);
    for (int i = 0; i < NP; i++) {
      Peak p = peaks[i];
      u.set4f("VP" + i, (float) p.x, (float) p.z, (float) p.h, (float) p.r);
    }
    u.set4f("CT", f[8], f[9], f[10], (float) sum);
    u.set4f("CM", (float) pres, (float) (.3 + .7 * pres), (float) (wavePhase % (2 * Math.PI * 1000)), (float) waveAmp);
    u.renderScale(renderScale);
  }

  /**
   * Per-frame shader constants (same maths as the page's VC frame()): CX/CY = rolled screen axes times the
   * focal length 1.35 (CX.w = 1.35), CT.rgb = tint (music-clock drift; CT.w is set to the peaks' sum by the caller).
   * cam = CA.xyzw, CB.xyzw from {@link #cam}.
   */
  /** Music presence step: target 0 when silent, else clamp((energy - .08) / .35); rises in 1.5 s, falls in 3 s. */
  static double presence(double p, boolean silent, double energy, double dt) {
    double tg = silent ? 0 : Math.min(1, Math.max(0, (energy - .08) / .35));
    return p + (tg - p) * (1 - Math.exp(-dt / (tg > p ? 1.5 : 3)));
  }

  /** Seconds of flight per second: .4 in silence, up to 1.15 with loud, energetic music (always > 0). */
  static double flightRate(double p, double energy) {
    return .4 + .75 * p * (.6 + .4 * energy);
  }

  static float[] frame(double[] cam, double mc, double pres) {
    double foc = 1.35;
    double gx = cam[4], gy = cam[5], gz = cam[6], roll = cam[3];
    double rx = gz, rz = -gx, rl = Math.hypot(rx, rz);
    rx /= rl; rz /= rl;
    double ux = gy * rz, uy = gz * rx - gx * rz, uz = -gy * rx;
    double cs = Math.cos(roll), sn = Math.sin(roll);
    double cyc = mc / 120, seg = Math.floor(cyc) % 3, fc = smooth(0, 1, cyc - Math.floor(cyc));
    double a = seg < .5 ? .04 : (seg < 1.5 ? .31 : .56), b = seg < .5 ? .31 : (seg < 1.5 ? .56 : 1.04);
    double hu = a + (b - a) * fc;
    double[] tn = hsv(hu - Math.floor(hu), .8, 1), dusk = {.52, .6, .78};   // music: rich tint; silence: grey-blue dusk
    for (int i = 0; i < 3; i++) tn[i] = dusk[i] + (tn[i] - dusk[i]) * pres;
    return new float[] {
        (float) (foc * (cs * rx - sn * ux)), (float) (foc * (-sn * uy)), (float) (foc * (cs * rz - sn * uz)), (float) foc,
        (float) (foc * (sn * rx + cs * ux)), (float) (foc * (cs * uy)), (float) (foc * (sn * rz + cs * uz)), 0f,
        (float) tn[0], (float) tn[1], (float) tn[2], 0f};
  }

  /** the shaders' hsv(). */
  static double[] hsv(double h, double s, double v) {
    double[] r = new double[3];
    double[] off = {0, 4, 2};
    for (int i = 0; i < 3; i++) {
      double x = h * 6 + off[i];
      x -= 6 * Math.floor(x / 6);
      double k = Math.min(1, Math.max(0, Math.abs(x - 3) - 1));
      r[i] = v * (1 + (k - 1) * s);
    }
    return r;
  }

  /** Peak number k placed beside the camera's position at time ta (same as the page's placePeak). */
  Peak place(int k, double ta) {
    double[] f = at(ta);
    double w = wideAmt(ta), side = k % 2 == 0 ? 1 : -1, s = k * .37 + 5;
    Peak p = new Peak();
    p.k = k;
    p.ridge = k % 3 == 2;
    p.r = p.ridge ? 2.2 + 1.0 * h21(s, 11) : 1.3 + .6 * h21(s, 11);
    double off = 3 + 1.2 * p.r + 1.5 * w + 2.5 * h21(s, 23);
    p.x = f[0] + side * off;
    p.z = f[2] + (h21(s, 13) - .5) * 2;
    p.amp = 1.6 + 2.0 * h21(s, 17);
    p.rank = h21(s, 19);
    return p;
  }

  /** One pool step (same as the page's poolStep); returns the heights' sum. camZ = the camera's z at t. */
  double poolStep(double t, double dt, double camZ, double loud, double bassS, double midS, double highS, double kick,
      double bg) {
    if (peaks[0] == null) {
      for (int k = 0; k < NP; k++) peaks[k] = place(k, LEAD0 + LEAD_SP * k);
      nextK = NP;
    }
    double sum = 0;
    for (int i = 0; i < NP; i++) {
      Peak p = peaks[i];
      if (p.z < camZ - 2.8 * p.r - .5) p = peaks[i] = place(nextK++, t + LEAD_NEW);   // passed: recycle ahead
      double on = smooth(p.rank - .12, p.rank + .12, .2 + .8 * loud);
      double drive = p.ridge ? .25 + .8 * midS + .6 * highS : .3 + 1.1 * bassS + .25 * kick;   // melody / bass
      double target = p.amp * (p.ridge ? .55 : 1) * loud * on * drive * (1 + .5 * bg);
      p.h += (target - p.h) * (1 - Math.exp(-dt / (target > p.h ? .3 : 1.5)));
      sum += p.h;
    }
    return sum;
  }

  // ---- terrain (same as the shader's height: partsH() + peaksD(), bass reaction 1.3 / .4) ----
  private static double fr(double x) { return x - Math.floor(x); }

  static double h21(double x, double y) {
    double a = fr(x * .1031), b = fr(y * .1031), c = fr(x * .1031);
    double d = a * (b + 33.33) + b * (c + 33.33) + c * (a + 33.33);
    a += d; b += d; c += d;
    return fr((a + b) * c);
  }

  static double vn(double x, double y) {
    double ix = Math.floor(x), iy = Math.floor(y);
    double fx = x - ix, fy = y - iy;
    fx = fx * fx * (3 - 2 * fx); fy = fy * fy * (3 - 2 * fy);
    double a = h21(ix, iy), b = h21(ix + 1, iy), c = h21(ix, iy + 1), d = h21(ix + 1, iy + 1);
    return (a + (b - a) * fx) * (1 - fy) + (c + (d - c) * fx) * fy;
  }

  static double fbm(double x, double y) {
    double a = .5, s = 0;
    for (int i = 0; i < 5; i++) {
      s += a * vn(x, y);
      double nx = 1.6 * x - 1.2 * y + 1.7, ny = 1.2 * x + 1.6 * y + 9.2;
      x = nx; y = ny; a *= .5;
    }
    return s;
  }

  static double hgt(double x, double z, double bass) {
    double h = fbm(x * .18, z * .18) * 2.2 - .6;
    double ridge = Math.exp(-x * x * .045), rf = 1 - Math.abs(fbm(x * .35 + 3, z * .22 + 3) * 2 - 1);
    h += ridge * (1 + 1.3 * bass) * rf * rf;
    double ax = Math.abs(x), ss = Math.min(1, Math.max(0, (ax - 4) / 10));
    h += .6 * .8 * ss * ss * (3 - 2 * ss) * fbm(x * .5, z * .5);
    double cx = Math.floor(x / 7), cz = Math.floor(z / 7);
    for (int j = -1; j <= 1; j++) {
      for (int i = -1; i <= 1; i++) {
        double ix = cx + i, iz = cz + j;
        if (h21(ix + 11, iz + 11) < .45) continue;
        double qx = (ix + .2 + .6 * h21(ix + 13, iz + 13)) * 7, qz = (iz + .2 + .6 * h21(ix + 17, iz + 17)) * 7;
        double a = 1.3 + 1.7 * h21(ix + 19, iz + 19), r = 1.4 + 1.1 * h21(ix + 23, iz + 23);
        double q = Math.hypot(x - qx, z - qz) / r;
        h += a * Math.exp(-q * q * .6 - q * 1.1) * (1 + .4 * bass);
      }
    }
    return h;
  }

  static double smooth(double a, double b, double x) {
    double u = Math.min(1, Math.max(0, (x - a) / (b - a)));
    return u * u * (3 - 2 * u);
  }

  /** 1 = high cruise, 0 = low pass through the valleys. */
  static double wideAmt(double t) {
    double p = t % CYC;
    return 1 - smooth(20, 27, p) + smooth(52, 59, p);
  }

  private static double clearance(double x, double z) {
    double g = -9;
    for (double dz = -.5; dz <= 4.5; dz += 1) {
      for (double dx = -.8; dx <= .8; dx += .8) g = Math.max(g, hgt(x + dx, z + dz, 1.2));
    }
    return g;
  }

  private static double yHigh(double x, double z) {
    return Math.max(3.6, hgt(x, z + 2, .3) + 2.2) + 1.2;
  }

  // ---- integration ----
  private void push(double x, double vx, double y, double vy, double z, double roll) {
    int s = (int) (count % CAP);
    rx[s] = x; rvx[s] = vx; ry[s] = y; rvy[s] = vy; rz[s] = z; rroll[s] = roll;
    count++;
  }

  private void step() {
    if (count == 0) {
      push(0, 0, yHigh(0, 0), 0, 0, 0);
      return;
    }
    int s = (int) ((count - 1) % CAP);
    double sx0 = rx[s], svx = rvx[s], sy = ry[s], svy = rvy[s], sz = rz[s], sroll = rroll[s];
    double t = (count - 1) * DT, w = wideAmt(t);
    double best = 1e9;
    double[] cx = new double[9], cc = new double[9];
    int n = 0;
    for (int dx = -4; dx <= 4; dx++) {
      double xc = sx0 + dx;
      double c = hgt(xc, sz + 4, 0.3) + hgt(xc, sz + 8, 0.3) * .8 + hgt(xc, sz + 13, 0.3) * .6 + .04 * dx * dx
          + .06 * Math.pow(Math.abs(xc) - 3.2, 2);
      cx[n] = xc; cc[n] = c; n++;
      best = Math.min(best, c);
    }
    double sw = 0, sxs = 0;
    for (int i = 0; i < n; i++) {
      double wt = Math.exp(-(cc[i] - best) / .35);
      sw += wt; sxs += wt * cx[i];
    }
    double xT = sxs / sw;
    xT = xT * (1 - w) + Math.sin(t * .07) * 1.5 * w;
    double ax = (xT - sx0) * .9 - 1.9 * svx;
    double vx = svx + ax * DT, x = sx0 + vx * DT;
    double z = sz + DT * (3.0 + 1.0 * w);
    double g = clearance(x, z);
    double yClose = g + .95, yWide = yHigh(x, z);
    double yT = yClose * (1 - w) + yWide * w;
    double ay = (yT - sy) * 2.2 - 2.6 * svy;
    double vy = svy + ay * DT, y = sy + vy * DT;
    if (y < g + .55) { y = g + .55; vy = Math.max(vy, 0); }
    double roll = sroll + (Math.max(-.06, Math.min(.06, -vx * .05)) - sroll) * (1 - Math.exp(-DT / .5));
    push(x, vx, y, vy, z, roll);
  }

  /** interpolated (x, y, z, roll) at time t. */
  double[] at(double t) {
    double i = Math.max(0, t) * HZ;
    long need = (long) Math.ceil(i) + 50;
    while (count <= need) step();
    long i0 = (long) Math.floor(i);
    if (i0 < count - CAP + 1) i0 = count - CAP + 1;   // never read overwritten states (time went backwards)
    double f = Math.min(1, Math.max(0, i - i0));
    int a = (int) (i0 % CAP), b = (int) ((i0 + 1) % CAP);
    return new double[] {rx[a] * (1 - f) + rx[b] * f, ry[a] * (1 - f) + ry[b] * f, rz[a] * (1 - f) + rz[b] * f,
        rroll[a] * (1 - f) + rroll[b] * f};
  }

  /** CA.xyzw, CB.xyzw. */
  double[] cam(double t) {
    double[] f = at(t + 1.2);
    double[] c = at(t);
    double w = wideAmt(t);
    double fx = f[0] - c[0], fz = f[2] - c[2];
    double hl = Math.hypot(fx, fz);
    double fy = -.16 * hl + .25 * (f[1] - c[1]);
    double n1 = Math.sqrt(fx * fx + fy * fy + fz * fz);
    fx /= n1; fy /= n1; fz /= n1;
    double wx = Math.sin(t * .05) * .5, wy = -.7, wz = 3;
    double n2 = Math.sqrt(wx * wx + wy * wy + wz * wz);
    wx /= n2; wy /= n2; wz /= n2;
    double gx = fx * (1 - w) + wx * w, gy = fy * (1 - w) + wy * w, gz = fz * (1 - w) + wz * w;
    double n3 = Math.sqrt(gx * gx + gy * gy + gz * gz);
    return new double[] {c[0], c[1], c[2], c[3] * (1 - w), gx / n3, gy / n3, gz / n3, w};
  }
}
