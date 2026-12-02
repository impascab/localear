package nl.neerdael.projectm.core.modes.logic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import nl.neerdael.projectm.core.audio.AudioFeatureTap;
import nl.neerdael.projectm.core.audio.AudioFeatures;
import nl.neerdael.projectm.core.audio.TestFeatures;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

/**
 * Reference values were produced by running VC from docs/cleanroom/preview/index.html in node.
 */
public class ModeLogicTest {
  private static File modesDir() {
    File f = new File("../app/src/main/assets/modes");
    if (!f.isDirectory()) f = new File("app/src/main/assets/modes");
    return f;
  }

  private static String read(File f) throws Exception {
    return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
  }

  private static void near(double[] exp, double[] got, int off) {
    for (int i = 0; i < exp.length; i++) assertEquals("index " + i, exp[i], got[off + i], 2e-9);
  }

  @Test
  public void valleyMatchesPage() {
    ValleyLogic v = new ValleyLogic(.6f);
    near(new double[] {0.001594439, 5.114650965, 2.000000000, 0, 0.004057216, -0.227227745, 0.973833195, 1},
        v.cam(0.5), 0);   // starts in the high cruise
    near(new double[] {5.550008590, 1.919021587, 164.516666667, -0.011590558, 0.057850426, -0.135021663,
        0.989152404, 0}, v.cam(47), 0);   // low pass
    near(new double[] {-4.033515639, 5.127837784, 3504.116666666, -0.028422819, 0.115032371, -0.195829153,
        0.973867802, 0}, v.cam(1000.2), 0);
  }

  @Test
  public void valleyMusicPeaksMatchPage() {
    ValleyLogic v = new ValleyLogic(.6f);
    ValleyLogic.Peak q = v.place(10, 50);
    near(new double[] {12.650817743, 174.136249692, 1.507553799, 1.907005418, 0.033345390},
        new double[] {q.x, q.z, q.r, q.amp, q.rank}, 0);
    assertTrue(!q.ridge);
    // 20 s at fixed inputs (loud .8, bass .6, mids .4, a kick every half second): same as the page's poolStep
    ValleyLogic w = new ValleyLogic(.6f);
    double sum = 0;
    for (int j = 0; j <= 600; j++) {
      double tj = j / 30.0;
      sum = w.poolStep(tj, j == 0 ? 0 : 1 / 30.0, w.at(tj)[2], .8, .6, .4, .3, j % 15 == 0 ? 1 : .3, 0);
    }
    double[][] exp = {
        {8.993914030, 104.697483263, 1.640702480, 1.835811627},
        {-4.343872274, 105.140218077, 1.024876698, 2.739346996},
        {11.761558155, 112.303782421, 0.000000000, 1.472460571},
        {-7.880473893, 71.879909463, 0.902595763, 2.762614530},
        {9.960844459, 77.621551777, 1.744171266, 1.739985555},
        {-7.230760987, 85.137179019, 2.101558456, 1.695750690},
        {9.881568412, 85.960110036, 0.900377687, 2.743537484},
        {-4.120798083, 92.431217585, 1.389333886, 1.454739761}};
    for (int i = 0; i < 8; i++) {
      ValleyLogic.Peak p = w.peaks[i];
      near(exp[i], new double[] {p.x, p.z, p.h, p.r}, 0);
    }
    assertEquals(9.703616237, sum, 2e-8);
  }

  @Test
  public void valleyMusicPeaksSinkInSilenceAndAvoidTheCamera() {
    ValleyLogic v = new ValleyLogic(.6f);
    double minQ = 1e9;
    for (int j = 0; j <= 30 * 400; j++) {
      double tj = j / 30.0;
      boolean quiet = (j / 900) % 4 == 3;   // every 4th 30 s block is silent
      double sum = v.poolStep(tj, j == 0 ? 0 : 1 / 30.0, v.at(tj)[2], quiet ? 0 : 1, 1, 1, 1, 1, 0);
      if (quiet && j % 900 > 300) assertTrue("flat after 10 s of silence: " + sum, sum < .05);
      double[] c = v.at(tj);
      for (ValleyLogic.Peak p : v.peaks) {
        if (p.h > .2) minQ = Math.min(minQ, Math.hypot(c[0] - p.x, c[2] - p.z) / p.r);
        assertTrue("slot recycled once passed", p.z >= c[2] - 2.8 * p.r - .5 - .2);
      }
    }
    assertTrue("camera keeps out of the peaks: " + minQ, minQ > 2.0);   // profile < .5 % of the height there
  }

  @Test
  public void valleyFrameConstantsMatchPage() {
    ValleyLogic v = new ValleyLogic(.6f);
    float[] f = ValleyLogic.frame(v.cam(47), 47.527358926, 1);   // music: rich tint
    nearF(new double[] {1.347729908, 0.015503618, -0.076705495, 1.35, -0.004978538, 1.337547724, 0.182869624, 0,
        1, 0.840853707, 0.2, 0}, f);
    f = ValleyLogic.frame(v.cam(47), 47.527358926, 0);           // silence: grey-blue dusk
    nearF(new double[] {1.347729908, 0.015503618, -0.076705495, 1.35, -0.004978538, 1.337547724, 0.182869624, 0,
        .52, .6, .78, 0}, f);
    f = ValleyLogic.frame(v.cam(64.1), 64.020361390, .5);
    nearF(new double[] {1.349924723, 0, 0.014256300, 1.35, -0.003239282, 1.314689418, 0.306726655, 0,
        0.707483809, 0.8, 0.49, 0}, f);
  }

  @Test
  public void valleyPresenceRampsAndFlightPhaseIsMonotonic() {
    // presence: ~1.5 s rise to music, ~3 s fall to silence (and silent / very low energy = target 0)
    double p = 0;
    for (int i = 0; i < 45; i++) p = ValleyLogic.presence(p, false, 1, 1 / 30.0);   // 1.5 s of music
    assertEquals(1 - Math.exp(-1), p, 1e-9);
    for (int i = 0; i < 300; i++) p = ValleyLogic.presence(p, false, 1, 1 / 30.0);
    assertTrue(p > .99);
    double q = p;
    for (int i = 0; i < 90; i++) q = ValleyLogic.presence(q, true, 1, 1 / 30.0);    // 3 s of silence
    assertEquals(p * Math.exp(-1), q, 1e-9);
    assertEquals(0, ValleyLogic.presence(0, false, .05, 1), 0);                      // very low energy = quiet
    // flight rate: slow in silence, faster with energy, always forward
    assertEquals(.4, ValleyLogic.flightRate(0, 1), 1e-12);
    assertEquals(1.15, ValleyLogic.flightRate(1, 1), 1e-12);
    assertTrue(ValleyLogic.flightRate(1, 0) > ValleyLogic.flightRate(.5, 0));
    ValleyLogic v = new ValleyLogic(.6f);
    Sink s = new Sink();
    double last = -1, lastZ = -1e9;
    for (int f = 0; f <= 1800; f++) {
      v.update(f / 30.0, 1 / 30.0, null, s);
      assertTrue(v.phase >= last);
      assertTrue("camera never moves backwards", s.v.get("CA")[2] >= lastZ - 1e-4);
      last = v.phase;
      lastZ = s.v.get("CA")[2];
    }
    assertEquals(60 * .4, v.phase, .05);   // no audio = silence: 40 % flight speed
  }

  @Test
  public void valleyIsFlatAndStillInSilence() {
    ValleyLogic v = new ValleyLogic(.6f);
    Sink s = new Sink();
    for (int f = 0; f <= 600; f++) v.update(f / 30.0, 1 / 30.0, null, s);
    float[] cm = s.v.get("CM");
    assertEquals(0f, cm[0], 0f);          // presence
    assertEquals(.3f, cm[1], 1e-6f);      // low rolling hills
    assertEquals(0f, cm[3], 0f);          // no waves
    assertEquals(0f, s.v.get("CT")[3], 0f);   // all music peaks down
    nearF(new double[] {.52, .6, .78}, s.v.get("CT"));   // dusk
  }

  private static void nearF(double[] exp, float[] got) {
    for (int i = 0; i < exp.length; i++) assertEquals("index " + i, exp[i], got[i], 2e-6);
  }

  @Test
  public void valleySetsFiniteUniformsWithoutAudio() {
    Sink s = new Sink();
    ValleyLogic v = new ValleyLogic(.6f);
    for (int f = 0; f <= 300; f++) v.update(f / 30.0, 1 / 30.0, null, s);
    assertEquals(.6f, s.scale, 0f);
    for (String k : new String[] {"CA", "CB", "CX", "CY", "CT", "CM", "VP0", "VP7"}) assertTrue(k, s.v.containsKey(k));
    assertEquals(0f, s.v.get("VP0")[2], 0f);   // no audio: the music peaks stay down
    assertEquals(0f, s.v.get("CT")[3], 0f);
    assertTrue(!s.v.containsKey("CK"));   // no light effects
    for (float[] x : s.v.values()) for (float y : x) assertTrue(!Float.isNaN(y) && !Float.isInfinite(y));
  }

  @Test
  public void starSwirlIntegratesTravelAndSwirl() {
    StarSwirlLogic s = new StarSwirlLogic(1f);
    s.advance(1, 1, 0, 0);
    assertEquals(.09 * 1.15, s.travel(), 1e-12);
    assertEquals(.12 * 1.25, s.swirl(), 1e-12);
    s.advance(.5, 0, 1, 1);   // kicks push the stars forward, bass speeds up the swirl
    assertEquals(.09 * 1.15 + .5 * .09 * 2.9, s.travel(), 1e-12);
    assertEquals(.12 * 1.25 + .5 * .12 * 1.35, s.swirl(), 1e-12);
    // per-frame colours (page SW.cam at t = 10, 64.3, 300)
    nearF(new double[] {0.6, 0.744085398, 1, 0, 1, 0.423871903, 0.4}, StarSwirlLogic.colours(10.805812355, 0));
    nearF(new double[] {0.824365926, 0.6, 1, 0.430353988, 1, 0.976548889, 0.4},
        StarSwirlLogic.colours(64.186786944, 0.860707976));
    nearF(new double[] {0.636004622, 1, 0.6, 0.002478752, 0.585993067, 0.4, 1},
        StarSwirlLogic.colours(298.159811322, 0.002478752));
    Sink u = new Sink();
    for (int f = 0; f <= 120; f++) s.update(f / 60.0, 1 / 60.0, null, u);
    assertTrue(u.v.containsKey("LB") && u.v.containsKey("LC"));
    float[] la = u.v.get("LA");
    assertTrue(la[0] > 0 && la[1] > 0 && la[0] < 64);
  }

  @Test
  public void defaultAndChristmasAreFiniteWithoutAudio() {
    Sink s = new Sink();
    new DefaultLogic(1f).update(1, 1 / 30.0, null, s);
    assertEquals(2f, s.v.get("FS")[0], 1e-6f);
    ChristmasLogic c = new ChristmasLogic(.42f);
    for (int f = 0; f <= 600; f++) c.update(f / 60.0, 1 / 60.0, null, s);
    assertEquals(.42f, s.scale, 0f);
    double[] cam = ChristmasLogic.globeCam(0);
    assertEquals(4.3 * Math.cos(0.9), cam[0], 1e-12);
    assertEquals(0.9, cam[1], 1e-12);
    for (float[] x : s.v.values()) for (float y : x) assertTrue(!Float.isNaN(y) && !Float.isInfinite(y));
  }

  @Test
  public void retroGlobeFxPuffsGlowAndChase() {
    ChristmasLogic.GlobeFx fx = new ChristmasLogic.GlobeFx();
    Sink s = new Sink();
    fx.upload(1, 0, s);
    for (float v : s.v.get("XPA")) assertEquals(99f, v, 0f);   // no puffs yet
    for (float v : s.v.get("XPB")) assertEquals(99f, v, 0f);
    assertEquals(0f, s.v.get("XM")[0], 0f);                     // no music yet
    // 3 s of music with steady bass (no kicks): presence rises with a 1.5 s time constant
    for (int k = 0; k < 90; k++) fx.step(k / 30.0, true, .8, .3, .2, 0, false, 0, .6, 1);
    assertEquals(1 - Math.exp(-2), fx.p, 1e-9);
    double en0 = fx.en, ch0 = fx.ch;
    assertTrue(en0 > 0 && ch0 > 0);
    // 1 s more, a kick onset every 15 steps (0.5 s)
    for (int k = 90; k < 120; k++) fx.step(k / 30.0, true, .8, .3, .2, k % 15 == 0 ? 1 : 0, k % 15 == 0, 0, .6, 1);
    assertEquals(2, fx.puffs);
    fx.upload(4.0, 1, s);
    assertEquals(1.0f, s.v.get("XPA")[0], 1e-6f);   // born at t = 3
    assertEquals(0.5f, s.v.get("XPA")[1], 1e-6f);   // born at t = 3.5
    assertEquals(99f, s.v.get("XPA")[2], 0f);
    assertTrue(s.v.get("XSA")[0] > .5f);              // the kick's bass is at the top of the song's range: a big puff
    assertEquals(99f, fx.age(1, 3.25), 0f);           // not born yet at t = 3.25
    assertEquals(fx.p, s.v.get("XM")[0], 1e-6);
    assertEquals(fx.en, s.v.get("GZ")[3], 1e-6);
    assertTrue(s.v.containsKey("XQ"));
    // the fire is stoked by the bass, well above the idle ember (.15); the chase runs on
    assertTrue(fx.fg > .9 && fx.fg <= 1.5);
    assertTrue(fx.ch > ch0 && fx.en > en0);
    // the ring keeps the last 8 puffs: the 9th onset reuses slot 0
    for (int k = 120; k < 120 + 7 * 15; k++) fx.step(k / 30.0, true, .2, .1, .1, 0, k % 15 == 0, 0, .6, 1);
    assertEquals(9, fx.puffs);
    assertEquals(210 / 30.0, fx.birth[0], 1e-12);
    // music stops: presence falls with a 3 s time constant, onsets no longer release puffs
    double p0 = fx.p;
    for (int k = 0; k < 90; k++) fx.step(8 + k / 30.0, false, 0, 0, 0, 0, k % 15 == 0, 0, 0, 0);
    assertEquals(p0 * Math.exp(-1), fx.p, 1e-9);
    assertEquals(9, fx.puffs);
    // long silence: steady low ember, no candle boost, the chase (almost) stops
    for (int k = 0; k < 900; k++) fx.step(11 + k / 30.0, false, 0, 0, 0, 0, false, 0, 0, 0);
    assertEquals(.15, fx.fg, 1e-3);
    assertEquals(0, fx.cg, 1e-3);
    double ch1 = fx.ch;
    fx.step(50, false, 0, 0, 0, 0, false, 0, 0, 0);
    assertEquals(ch1, fx.ch, 1e-4);
  }

  @Test
  public void retroGlobeSilenceFromTheStart() {
    ChristmasLogic.GlobeFx fx = new ChristmasLogic.GlobeFx();
    // silent (or no audio): kicks detected in room noise release nothing and nothing moves
    for (int k = 0; k < 300; k++) fx.step(k / 30.0, false, .9, .9, .9, 1, true, 1, 1, 1);
    assertEquals(0, fx.puffs);
    assertEquals(0, fx.p, 0);
    assertEquals(0, fx.ch, 0);   // static chase phase
    assertEquals(0, fx.en, 0);
    assertEquals(.15, fx.fg, 1e-12);
    assertTrue(!ChristmasLogic.musicOn(null, 0));
  }

  @Test
  public void christmasSetsRetroGlobeUniformsWithoutAudio() {
    Sink s = new Sink();
    ChristmasLogic c = new ChristmasLogic(.25f);
    for (int f = 0; f <= 300; f++) c.update(f / 30.0, 1 / 30.0, null, s);
    for (String k : new String[] {"GZ", "XM", "XN", "XQ", "XT", "XS", "XPA", "XPB", "XSA", "XSB"}) assertTrue(k, s.v.containsKey(k));
    assertEquals(99f, s.v.get("XS")[0], 0f);                     // no shooting star
    // the globe sleeps: star, tree and roof lights, house windows, lanterns + lamp post all off; cool night (no warmth)
    for (float v : s.v.get("XN")) assertEquals(0f, v, 0f);
    assertEquals(0f, s.v.get("XM")[1], 0f);
    assertEquals(0f, s.v.get("XM")[2], 0f);
    for (float v : s.v.get("XPA")) assertEquals(99f, v, 0f);   // no kicks, no puffs
    assertEquals(0f, s.v.get("XM")[0], 0f);                     // no music presence
    assertEquals(0f, s.v.get("GZ")[0], 0f);                     // the light chase stands still
    assertEquals(.15f, s.v.get("GZ")[1], 1e-6f);                 // low steady ember
    assertEquals(0f, s.v.get("GX")[1], 0f);                     // no snow swirl
    float fl = s.v.get("GX")[2];
    assertEquals(0.004 * 10, fl, 1e-3);                          // snow almost still (0.004/s)
    for (float[] x : s.v.values()) for (float y : x) assertTrue(!Float.isNaN(y) && !Float.isInfinite(y));
  }

  /** Group levels in the order star, windows, tree, roof, wreath, lanterns (from the uploaded XN / XM). */
  private static float[] groups(Sink s) {
    float[] xn = s.v.get("XN"), xm = s.v.get("XM");
    return new float[] {xn[0], xn[3], xn[1], xn[2], xm[3], xm[1]};
  }

  @Test
  public void retroGlobeSwitchOnOrder() {
    for (int g = 0; g <= ChristmasLogic.GlobeFx.WREATH; g++) {
      assertEquals(0, ChristmasLogic.GlobeFx.stage(0, g), 0);
      assertEquals(1, ChristmasLogic.GlobeFx.stage(1, g), 0);
    }
    assertEquals(0, ChristmasLogic.GlobeFx.warmth(0), 0);
    assertEquals(1, ChristmasLogic.GlobeFx.warmth(1), 0);
    // busy music starts: each group passes half brightness after the previous one, all within ~5 s
    ChristmasLogic.GlobeFx fx = new ChristmasLogic.GlobeFx();
    double[] half = new double[6];
    java.util.Arrays.fill(half, Double.NaN);
    Sink s = new Sink();
    for (int k = 0; k < 300; k++) {
      fx.step(k / 30.0, true, .5, .3, .2, 0, false, 0, .9, 1);
      fx.upload((k + 1) / 30.0, 1, s);
      float[] lv = groups(s);
      for (int g = 0; g < 6; g++) if (Double.isNaN(half[g]) && lv[g] >= .5) half[g] = (k + 1) / 30.0;
    }
    for (int g = 0; g < 6; g++) assertTrue("group " + g + " switched on", !Double.isNaN(half[g]));
    for (int g = 1; g < 6; g++) assertTrue("group " + g + " after " + (g - 1), half[g] > half[g - 1]);
    assertTrue(half[0] < .6 && half[5] < 6.0);
    for (float v : groups(s)) assertTrue(v > .99f);   // all on after 10 s
    // music stops: the lanterns go out first, the star last
    for (int k = 0; k < 60; k++) fx.step(10 + k / 30.0, false, 0, 0, 0, 0, false, 0, 0, 0);
    fx.upload(12, 1, s);
    float[] lv = groups(s);
    assertTrue(lv[5] < lv[0]);
    // calm music: one soft group (the star and the house windows) only
    fx = new ChristmasLogic.GlobeFx();
    for (int k = 0; k < 600; k++) fx.step(k / 30.0, true, .5, .3, .2, 0, false, 0, .02, .5);
    fx.upload(20, 1, s);
    lv = groups(s);
    for (int g = 0; g < 2; g++) assertTrue("calm group " + g, lv[g] > .99f);
    for (int g = 2; g < 6; g++) assertEquals("calm group " + g, 0f, lv[g], 1e-3f);
  }

  @Test
  public void retroGlobeBusyGroupsHaveHysteresis() {
    ChristmasLogic.GlobeFx fx = new ChristmasLogic.GlobeFx();
    // busy level hovering around the roof threshold (between BUSY_OFF and BUSY_ON): no flicker once on
    for (int k = 0; k < 600; k++) fx.step(k / 30.0, true, .5, .3, .2, 0, false, 0, .4, .8);
    assertTrue(fx.on[1]);
    int flips = 0;
    boolean last = fx.on[1];
    for (int k = 600; k < 1800; k++) {
      double act = .2 + .05 * Math.sin(k / 30.0 * 2);   // wobbling busy, below the on threshold but above off
      fx.step(k / 30.0, true, .5, .3, .2, 0, false, 0, act, .8);
      if (fx.on[1] != last) { flips++; last = fx.on[1]; }
    }
    assertTrue("flips " + flips, flips <= 1);
  }

  @Test
  public void retroGlobeShaderHasNoDropTilt() throws Exception {
    File f = new File(modesDir(), "xmas-globe-psx.glsl");
    assumeTrue("generated assets present", f.isFile());
    String src = read(f);
    // the PSX globe no longer tilts or swirls on drops: it reads neither GY.w (drop shake) nor a wobble()
    assertTrue(!src.contains("GY.w") && !src.contains("wobble(") && !src.contains("shakeAmp"));
    assertTrue(src.contains("XM.x") && src.contains("XN.x"));   // driven by the music presence and switch-on levels instead
    // and by the per-part reactions: thump, highs, colour mood, light level (XQ), door wreath (XM.w)
    assertTrue(src.contains("XQ.x") && src.contains("XQ.y") && src.contains("XQ.z") && src.contains("XQ.w") && src.contains("XM.w"));
  }

  @Test
  public void cozyFireRunsOnFireLogicWithAForwardFlame() throws Exception {
    File m = new File(modesDir(), "modes.json"), f = new File(modesDir(), "cozy-fire.glsl");
    assumeTrue("generated assets present", m.isFile() && f.isFile());
    String man = read(m), src = read(f);
    int at = man.indexOf("\"id\": \"cozy-fire\"");
    if (at < 0) at = man.indexOf("\"id\":\"cozy-fire\"");
    assertTrue(at >= 0);
    String row = man.substring(at, Math.min(man.length(), man.indexOf("\"id\"", at + 10) > 0 ? man.indexOf("\"id\"", at + 10) : man.length()));
    assertTrue(row.replace(" ", "").contains("\"logic\":\"FireLogic\""));
    // the shader reads the presence and the slow light energy; the flame advection never uses an audio-scaled speed
    assertTrue(src.contains("XM.x") && src.contains("GZ.w"));
    assertTrue(src.contains("#define FSPD 1.") && !src.contains("*sp)") && !src.contains("T*1.05*sp"));
  }

  /** Feeds a gate one snapshot per 1/30 s from t0 to t1 with onsets every `every` s (NaN = none) at volume v. */
  private static boolean feed(MusicPresence.Gate g, double t0, double t1, double every, float v) {
    boolean on = false;
    double last = Double.NaN;
    for (double t = t0; t < t1; t += 1 / 30.0) {
      if (!Double.isNaN(every) && (Double.isNaN(last) || t - last >= every)) last = t;
      on = g.update(TestFeatures.at(t).energy(.5f).onsets(last, Double.NaN, Double.NaN).volume(v).build(), t);
    }
    return on;
  }

  @Test
  public void musicGateIgnoresStrayNoise() {
    MusicPresence.Gate g = new MusicPresence.Gate("t");
    // one bump in a quiet room (the auto gain makes it look loud): stays asleep
    assertTrue(!g.update(TestFeatures.at(10).energy(.9f).onsets(10, Double.NaN, Double.NaN).volume(.3f).build(), 10));
    assertTrue(!feed(g, 10.1, 13, Double.NaN, .3f));
    // a fridge, a fan or talking: onsets now and then, but a real volume under the wake level: asleep
    assertTrue(!feed(new MusicPresence.Gate("t"), 0, 6, 0.5, .15f));
    // a real beat at a normal volume wakes it within ~2 s
    MusicPresence.Gate b = new MusicPresence.Gate("t");
    assertTrue(feed(b, 0, 1.6, 0.5, .3f));
    // a quiet bridge: one onset every 2.5 s at a low volume keeps it awake
    assertTrue(feed(b, 1.6, 10, 2.5, .12f));
    // the music stops: asleep after the hit window
    assertTrue(!feed(b, 10, 14, Double.NaN, .02f));
    // quiet hum with onsets after the music: under the keep level, asleep
    assertTrue(!feed(b, 14, 20, 0.4, .05f));
    // unknown volume (test feeds) does not hold it back
    assertTrue(feed(new MusicPresence.Gate("t"), 0, 2, 0.5, -1f));
    assertTrue(!new MusicPresence.Gate("t").update(null, 0));
  }

  @Test
  public void musicPresenceNeedsRhythmOnsets() {
    assertTrue(!MusicPresence.playing(null, 0));
    AudioFeatures a = TestFeatures.make(10, .5f, .5f, .3f, 9.0, Double.NaN, false);
    assertTrue(MusicPresence.playing(a, 10) && MusicPresence.playing(a, 11.9));
    assertTrue(!MusicPresence.playing(a, 12.1));                                   // 3 s without a hit: quiet
    assertTrue(MusicPresence.playing(TestFeatures.make(10, .5f, .5f, 0, Double.NaN, 11.5, false), 12.1));   // hats count
    assertTrue(!MusicPresence.playing(TestFeatures.make(10, .5f, .5f, 0, 9.9, 9.9, true), 10));            // silent flag
    assertTrue(!MusicPresence.playing(TestFeatures.make(10, .9f, .9f, 0, Double.NaN, Double.NaN, false), 10)); // no hit yet
    assertTrue(!ChristmasLogic.musicOn(TestFeatures.make(10, .02f, .5f, 0, 9.9, 9.9, false), 10));       // energy floor
    assertTrue(ChristmasLogic.musicOn(a, 10));
    assertEquals(1 - Math.exp(-1), MusicPresence.step(0, true, 1.5), 1e-12);
    assertEquals(Math.exp(-1), MusicPresence.step(1, false, 3), 1e-12);
  }

  @Test
  public void fireAndValleyGoQuietWhenOnlyAFaintSoundRemains() {
    Sink s = new Sink();
    FireLogic fire = new FireLogic(1f);
    ValleyLogic valley = new ValleyLogic(1f);
    // 4 s of music with fresh hits
    for (int f = 0; f < 120; f++) {
      double now = AudioFeatureTap.now();
      AudioFeatures a = TestFeatures.make(now, .7f, .6f, .5f, now - .1, now - .05, false);
      fire.update(f / 30.0, 1 / 30.0, a, s);
      valley.update(f / 30.0, 1 / 30.0, a, s);
    }
    assertTrue(s.v.get("XM")[0] > .9f && s.v.get("GZ")[3] > .2f);
    assertTrue(s.v.get("CM")[0] > .5f);
    // auto-gain keeps the energy high, but the hits stopped 5 s ago: both fade to their quiet look
    for (int f = 120; f < 120 + 600; f++) {
      double now = AudioFeatureTap.now();
      AudioFeatures a = TestFeatures.make(now, .7f, .6f, 0, now - 5, now - 5, false);
      fire.update(f / 30.0, 1 / 30.0, a, s);
      valley.update(f / 30.0, 1 / 30.0, a, s);
    }
    assertTrue(s.v.get("XM")[0] < .01f && s.v.get("GZ")[3] < .01f);
    assertTrue(s.v.get("CM")[0] < .01f);
    for (float[] x : s.v.values()) for (float y : x) assertTrue(!Float.isNaN(y) && !Float.isInfinite(y));
  }

  @Test
  public void cozyFireGlowSwellsSoftlyAndGoesQuietInSilence() {
    ChristmasLogic.GlobeFx fx = new ChristmasLogic.GlobeFx();
    // 10 s of music with a kick every 0.5 s: the room glow energy (GZ.w) never jumps by more than ~3% per frame
    double prev = fx.en, maxStep = 0;
    for (int k = 0; k < 300; k++) {
      boolean onset = k % 15 == 0;
      fx.step(k / 30.0, true, onset ? 1 : .2, .3, .3, onset ? 1 : 0, onset, 0, .5, .9);
      maxStep = Math.max(maxStep, Math.abs(fx.en - prev));
      prev = fx.en;
    }
    assertTrue("glow step " + maxStep, maxStep < .03);
    assertTrue(fx.p > .99 && fx.en > .3);
    // silence: presence (lights, candles, fire size) falls to ~0 within ~15 s, smoothly
    double p0 = fx.p, maxDrop = 0;
    for (int k = 0; k < 450; k++) {
      double before = fx.p;
      fx.step(10 + k / 30.0, false, 0, 0, 0, 0, false, 0, 0, 0);
      maxDrop = Math.max(maxDrop, before - fx.p);
    }
    assertTrue(fx.p < .01 && fx.en < .01);
    assertTrue(maxDrop < p0 / 30 / 3 * 1.01 + 1e-9);   // fall time constant 3 s
  }

  // ---- Retro Snow Globe: song-relative levels and the synthetic review tracks (template.html &track=) ----

  @Test
  public void songRangeMapsWithinTheSongsOwnRange() {
    SongRange r = new SongRange();
    assertEquals(0, r.map(.5), 0);                       // nothing seen yet
    // a song swinging between .2 and 1.0 (period 2 s): the range settles on it
    for (int k = 0; k < 600; k++) r.step(.6 + .4 * Math.sin(k / 30.0 * Math.PI), 1 / 30.0);
    assertTrue("range " + r.lo() + ".." + r.hi(), r.hi() > .85 && r.lo() < .35);
    assertEquals(1, r.map(1.0), 1e-9);
    assertEquals(0, r.map(.2), 1e-9);
    assertEquals(.5, r.map(.6), .1);
    // steady loud: ~1; steady near-silent: not stretched to full (x / minSpan)
    SongRange loud = new SongRange(), soft = new SongRange();
    for (int k = 0; k < 300; k++) { loud.step(.9, 1 / 30.0); soft.step(.05, 1 / 30.0); }
    assertEquals(1, loud.map(.9), 1e-9);
    assertEquals(.05 / SongRange.MIN_SPAN, soft.map(.05), 1e-9);
    // a quiet passage after a loud part maps low at first, and the range forgets the loud part over ~20 s
    SongRange e = new SongRange(.6);
    for (int k = 0; k < 900; k++) e.step(.9, 1 / 30.0);
    double q0 = e.step(.4, 1 / 30.0);
    for (int k = 0; k < 600; k++) e.step(.4, 1 / 30.0);
    double q20 = e.map(.4);
    assertTrue("quiet passage " + q0 + " -> " + q20, q0 < .2 && q20 > q0 + .3);
    // NaN input counts as 0, output stays in 0..1
    double v = e.step(Double.NaN, 1 / 30.0);
    assertTrue(v >= 0 && v <= 1);
  }

  /** Steady synthetic track (same shapes and analysis values as TRACKS in template.html). */
  private static final class Track {
    final double bpm, kA, kE, bB, hA, hE, hB, md, ac, en, ba, bh, br, vo;
    Track(double bpm, double kA, double kE, double bB, double hA, double hE, double hB, double md, double ac, double en,
        double ba, double bh, double br, double vo) {
      this.bpm = bpm; this.kA = kA; this.kE = kE; this.bB = bB; this.hA = hA; this.hE = hE; this.hB = hB; this.md = md;
      this.ac = ac; this.en = en; this.ba = ba; this.bh = bh; this.br = br; this.vo = vo;
    }
  }
  static final Track BALLAD = new Track(70, .35, 2, .22, .25, 1, .15, .35, .08, .35, .45, .07, .26, .3);
  static final Track BASS = new Track(120, 1, 1, .75, .15, 2, .1, .4, .25, .8, .78, .04, .18, .85);
  static final Track HATS = new Track(120, .2, 8, .06, 1, .25, .75, .35, .75, .6, .28, .3, .5, .6);
  static final Track DANCE = new Track(128, 1, 1, .6, .9, .25, .7, .7, .95, .95, .6, .16, .34, .95);
  static final Track LOUD_SLOW = new Track(72, 1, 1, .7, .3, 1, .25, .6, .3, .9, .65, .08, .24, .92);
  static final Track QUIET_FAST = new Track(160, .3, 2, .15, .55, .5, .4, .3, .7, .3, .38, .15, .4, .22);

  /** Averages over the last 10 s of a 40 s run of fx on track tr (null = silence). */
  static final class Run {
    double fire, highs, candles, chase, chaseSpeed, mood, dim, busy, thumpMax, puffMean, tone, vol, fall, density,
        hatMax, owlAbsMax;
    float[] groups;
    long puffs, stars;
    int owlSignFlips;
  }

  static Run run(Track tr) {
    ChristmasLogic.GlobeFx fx = new ChristmasLogic.GlobeFx();
    ChristmasLogic.GlobeFx.In in = new ChristmasLogic.GlobeFx.In();
    Run r = new Run();
    long kLast = -1, hLast = -1, puffs0 = 0;
    int n = 0;
    double ch0 = 0, lastOw = 0;
    for (int k = 0; k < 1200; k++) {
      double t = k / 30.0;
      if (tr == null) { fx.step(t, in.set(false, 0, 0, 0, 0, false, 0, 0, 0)); }
      else {
        double beat = t * tr.bpm / 60, spb = 60 / tr.bpm;
        double kAge = (beat / tr.kE - Math.floor(beat / tr.kE)) * tr.kE * spb;
        double hAge = (beat / tr.hE - Math.floor(beat / tr.hE)) * tr.hE * spb;
        double sAge = ((beat + 1) / 2 - Math.floor((beat + 1) / 2)) * 2 * spb;
        long kIdx = (long) Math.floor(beat / tr.kE), hIdx = (long) Math.floor(beat / tr.hE);
        boolean onset = kIdx != kLast;
        in.hatOnset = hIdx != hLast && hLast >= 0;
        kLast = kIdx;
        hLast = hIdx;
        double pad = .85 + .15 * Math.sin(t * .37);
        double kick = tr.kA * Math.exp(-kAge * 7), hat = tr.hA * Math.exp(-hAge * 20);
        double bass = Math.min(1.2, .8 * kick + tr.bB * pad), high = Math.min(1.2, .6 * hat + tr.hB * pad);
        in.set(true, bass, tr.md * pad, high, Math.exp(-kAge * 7), onset, Math.exp(-hAge * 20), tr.ac,
            tr.en * (.92 + .08 * Math.sin(t * .29)));
        in.balBass = tr.ba; in.balHigh = tr.bh; in.bright = tr.br; in.tempo = tr.bpm; in.tempoConf = .9;
        in.volume = tr.vo; in.snare = tr.ac > .5 ? Math.exp(-sAge * 9) : 0; in.owl = Math.exp(-hAge * 8);
        fx.step(t, in);
      }
      if (k == 900) { ch0 = fx.ch; puffs0 = fx.puffs; }
      if (k >= 900) {
        n++;
        r.fire += fx.fg; r.highs += fx.hi; r.candles += fx.cg; r.chase += fx.en; r.mood += fx.mood; r.dim += fx.dim;
        r.busy += fx.bz; r.thumpMax = Math.max(r.thumpMax, fx.th); r.tone += fx.tone; r.vol += fx.vol;
        r.fall += fx.fallRate(); r.density += fx.in; r.hatMax = Math.max(r.hatMax, fx.hb);
        r.owlAbsMax = Math.max(r.owlAbsMax, Math.abs(fx.ow));
        if (fx.ow * lastOw < 0) r.owlSignFlips++;
        if (Math.abs(fx.ow) > .05) lastOw = fx.ow;
      }
    }
    r.fire /= n; r.highs /= n; r.candles /= n; r.chase /= n; r.mood /= n; r.dim /= n; r.busy /= n; r.tone /= n;
    r.vol /= n; r.fall /= n; r.density /= n;
    r.chaseSpeed = (fx.ch - ch0) / 10;
    r.puffs = fx.puffs - puffs0;
    r.stars = fx.stars;
    double ps = 0;
    for (double v : fx.strength) ps += v;
    r.puffMean = ps / fx.strength.length;
    Sink s = new Sink();
    fx.upload(40, 1, s);
    r.groups = groups(s);
    return r;
  }

  @Test
  public void retroGlobeReactsDifferentlyToEachKindOfMusic() {
    Run ballad = run(BALLAD), bass = run(BASS), hats = run(HATS), dance = run(DANCE), silence = run(null);
    // bass-heavy: hot fire, big puffs on every kick, thumps, warm tone; little sparkle. Bright hi-hats: the reverse
    assertTrue("fire bass " + bass.fire + " hats " + hats.fire, bass.fire > hats.fire + .5);
    assertTrue("highs hats " + hats.highs + " bass " + bass.highs, hats.highs > bass.highs + .35);
    assertTrue("candles", hats.candles > bass.candles + .4);
    assertTrue("thump bass " + bass.thumpMax + " hats " + hats.thumpMax, bass.thumpMax > .6 && hats.thumpMax < .2);
    assertTrue("puffs " + bass.puffMean + " " + hats.puffMean, bass.puffMean > .8 && hats.puffMean < bass.puffMean - .4);
    assertTrue(bass.puffs > 3 * hats.puffs);
    assertTrue("tone bass " + bass.tone + " hats " + hats.tone, bass.tone < .15 && hats.tone > .85);
    // ballad: one soft group (star + windows); warm calm colours; a slow chase that mostly breathes; dim; few slow flakes
    assertTrue("ballad busy " + ballad.busy, ballad.busy < .25);
    for (int g = 0; g < 2; g++) assertTrue(ballad.groups[g] > .99f);
    for (int g = 3; g < 6; g++) assertEquals(0f, ballad.groups[g], 1e-3f);
    assertTrue("ballad mood " + ballad.mood, ballad.mood < .1);
    assertTrue("ballad chase " + ballad.chase, ballad.chase < .1);
    assertTrue("dim " + ballad.dim + " vs " + dance.dim, ballad.dim < dance.dim - .35);
    assertTrue("density " + ballad.density + " vs " + dance.density, ballad.density < .3 && dance.density > .85);
    assertTrue("fall " + ballad.fall + " vs " + dance.fall, dance.fall > 5 * ballad.fall);
    // busy dance: every group, full colours, a fast full chase, a blizzard
    for (float v : dance.groups) assertTrue(v > .99f);
    assertTrue("dance mood " + dance.mood, dance.mood > .9 && dance.chase > .9);
    assertTrue("chase speed " + dance.chaseSpeed + " vs " + ballad.chaseSpeed, dance.chaseSpeed > 10 * ballad.chaseSpeed);
    // bass-heavy, medium busy: tree, roof and wreath, no lanterns
    assertTrue(bass.groups[3] > .99f && bass.groups[4] > .99f && bass.groups[5] < .01f);
    // silence: asleep
    for (float v : silence.groups) assertEquals(0f, v, 0f);
    assertEquals(.15, silence.fire, 1e-9);
    assertEquals(0, silence.highs + silence.candles + silence.chase + silence.thumpMax + silence.chaseSpeed, 0);
    assertEquals(0, silence.puffs);
  }

  @Test
  public void retroGlobeTempoVolumeAndBigMoments() {
    Run loudSlow = run(LOUD_SLOW), quietFast = run(QUIET_FAST), dance = run(DANCE), ballad = run(BALLAD);
    // a slow song moves slowly even when it is as loud as the dance track
    assertTrue("loud slow vol " + loudSlow.vol, Math.abs(loudSlow.vol - dance.vol) < .1);
    assertTrue("fall " + loudSlow.fall + " vs " + dance.fall, loudSlow.fall < .5 * dance.fall);
    assertTrue("chase " + loudSlow.chaseSpeed + " vs " + dance.chaseSpeed, loudSlow.chaseSpeed < .3 * dance.chaseSpeed);
    // a quiet song: dim moon / room and thin smoke (XT.w), dimmer lights, even when it is fast
    assertTrue("quiet vol " + quietFast.vol + " ballad " + ballad.vol, quietFast.vol < .3 && ballad.vol < .35 && dance.vol > .85);
    assertTrue(quietFast.dim < dance.dim - .2);
    assertTrue("quiet fast falls faster than loud slow per busy", quietFast.fall > ballad.fall);
    // no shooting star without a big moment (none of the steady tracks has one)
    for (Run r : new Run[] {loudSlow, quietFast, dance, ballad, run(BASS), run(HATS)}) assertEquals(0, r.stars);
    // snare hits bob the snowman's hat; hi-hats make the owl blink and turn (alternating direction)
    assertTrue("hat bob " + dance.hatMax + " ballad " + ballad.hatMax, dance.hatMax > .5 && ballad.hatMax < .01);
    assertTrue("owl " + dance.owlAbsMax + " flips " + dance.owlSignFlips, dance.owlAbsMax > .55 && dance.owlSignFlips > 20);
  }

  @Test
  public void retroGlobeShootingStarOnDropsAndCrashesAtMostEvery8s() {
    ChristmasLogic.GlobeFx fx = new ChristmasLogic.GlobeFx();
    ChristmasLogic.GlobeFx.In in = new ChristmasLogic.GlobeFx.In();
    Sink s = new Sink();
    for (int k = 0; k < 600; k++) {
      double t = k / 30.0;
      in.set(true, .5, .4, .3, Math.exp(-(t % .5) * 7), k % 15 == 0, Math.exp(-(t % .25) * 20), .5, .8);
      in.drop = k == 300 || k == 390;                 // two drops 3 s apart: one star
      // a cymbal crash (sudden treble jump) at 17 s: too soon after the first star (10 s)... and again at 19 s: a star
      if (k == 510 || k == 570) in.high = 1.2;
      fx.step(t, in);
      in.drop = false;
      if (k == 330) { fx.upload(t, 1, s); assertEquals(1, s.v.get("XS")[0], .05); }
    }
    assertEquals(2, fx.stars);
    assertEquals(570 / 30.0, fx.starBirth, 1e-9);
    fx.upload(20 + 5, 1, s);
    assertEquals(99f, s.v.get("XS")[0], 0f);           // gone after 3 s
  }

  @Test
  public void retroGlobeSnowFollowsBusyAndQuietPartsDim() {
    // through ChristmasLogic: calm music = sparse slow snow, busy music = thick faster snow
    double[] calm = snowAndLight(.08f, .35f, 600, 0, 0), busy = snowAndLight(.95f, .95f, 600, 0, 0);
    assertTrue("density " + calm[0] + " " + busy[0], busy[0] > calm[0] + .5);
    assertTrue("fall speed " + calm[1] + " " + busy[1], busy[1] > 2.5 * calm[1]);
    // a soft passage inside a loud song dims the lights within a few seconds (song-relative volume)
    double[] loud = snowAndLight(.9f, .9f, 900, 0, 0), soft = snowAndLight(.9f, .9f, 900, .3f, .35f);
    assertTrue("light " + loud[2] + " -> " + soft[2], soft[2] < loud[2] - .2);
  }

  /** Runs ChristmasLogic f frames at 30 fps with kicks + hats; then 8 s with busy/energy changed (if soft > 0).
   *  Returns (GX.x density, fall speed per s over the last 5 s, XQ.w light level). */
  private static double[] snowAndLight(float busy, float energy, int frames, float softBusy, float softEnergy) {
    Sink s = new Sink();
    ChristmasLogic c = new ChristmasLogic(.25f);
    int total = frames + (softBusy > 0 ? 240 : 0);
    float fl0 = 0;
    for (int f = 0; f < total; f++) {
      double t = f / 30.0, now = AudioFeatureTap.now();
      boolean soft = f >= frames;
      float b = soft ? softBusy : busy, e = soft ? softEnergy : energy;
      double kAge = t % .5, hAge = t % .25;
      AudioFeatures a = TestFeatures.make(now, e, .5f, .4f, .4f, b, now - kAge, now - hAge, false);
      c.update(t, 1 / 30.0, a, s);
      if (f == total - 150) fl0 = s.v.get("GX")[2];
    }
    return new double[] {s.v.get("GX")[0], (s.v.get("GX")[2] - fl0) / 5.0, s.v.get("XQ")[3]};
  }

  static final class Sink implements ModeLogic.UniformSink {
    final Map<String, float[]> v = new HashMap<>();
    String text;
    float alpha, scale;
    @Override public void set1f(String n, float x) { v.put(n, new float[] {x}); }
    @Override public void set2f(String n, float x, float y) { v.put(n, new float[] {x, y}); }
    @Override public void set3f(String n, float x, float y, float z) { v.put(n, new float[] {x, y, z}); }
    @Override public void set4f(String n, float x, float y, float z, float w) { v.put(n, new float[] {x, y, z, w}); }
    @Override public void label(String t, float a) { text = t; alpha = a; }
    @Override public void renderScale(float sc) { scale = sc; }
  }
}
