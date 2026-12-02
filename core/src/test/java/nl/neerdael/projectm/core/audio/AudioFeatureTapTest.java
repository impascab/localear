package nl.neerdael.projectm.core.audio;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

public class AudioFeatureTapTest {
    private static final int RATE = 44100;
    private static final double T0 = 1000.0;

    private static final class FakeClock implements AudioFeatureTap.Clock {
        double t = T0;

        @Override
        public double now() {
            return t;
        }
    }

    /** Synthetic signal as a function of the sample index. */
    private interface Signal {
        double at(long n);
    }

    private static double noise(long n) {
        long x = n * 0x9E3779B97F4A7C15L + 0x632BE59BD9B4E019L;
        x ^= x >>> 31;
        x *= 0xBF58476D1CE4E5B9L;
        x ^= x >>> 29;
        return ((x >>> 11) * 0x1.0p-53) * 2.0 - 1.0;
    }

    /** Kick-like click: pitch-swept sine with an 80 ms decay plus a 4 ms noise transient. */
    private static double kick(double since, long n) {
        if (since < 0.0) {
            return 0.0;
        }
        double phase = 2.0 * Math.PI * (50.0 * since + 3.0 * (1.0 - Math.exp(-since / 0.03)));
        return 0.7 * Math.sin(phase) * Math.exp(-since / 0.08)
                + 0.3 * noise(n) * Math.exp(-since / 0.004);
    }

    private static Signal clickTrack(final double bpm, final double offset) {
        final double period = 60.0 / bpm;
        return new Signal() {
            @Override
            public double at(long n) {
                double t = n / (double) RATE - offset;
                if (t < 0) {
                    return 0.0;
                }
                double since = t - Math.floor(t / period) * period;
                return kick(since, n);
            }
        };
    }

    private static final Signal SILENCE = new Signal() {
        @Override
        public double at(long n) {
            return 0.0;
        }
    };

    /** Feeds {@code seconds} of signal as 10 ms PCM16 chunks, sampling latest() at ~60 Hz. */
    private static void feedPcm16(AudioFeatureTap tap, FakeClock clock, Signal signal,
            long[] sampleCursor, double seconds, Observer observer) {
        int chunk = RATE / 100;
        short[] buf = new short[chunk];
        int chunks = (int) Math.round(seconds * 100);
        double nextFrame = clock.t;
        for (int c = 0; c < chunks; c++) {
            for (int i = 0; i < chunk; i++) {
                double v = signal.at(sampleCursor[0]++);
                buf[i] = (short) Math.max(-32768, Math.min(32767, Math.round(v * 32767)));
            }
            clock.t = T0 + sampleCursor[0] / (double) RATE;
            tap.addPcm16(buf, chunk, RATE);
            while (clock.t >= nextFrame) {
                observer.frame(tap.latest());
                nextFrame += 1.0 / 60.0;
            }
        }
    }

    /**
     * Simulates android.media.audiofx.Visualizer: a 1024-sample unsigned 8-bit window of the most
     * recent audio about every 50 ms (with jitter), sampling latest() at ~60 Hz in between.
     */
    private static void feedPcm8(AudioFeatureTap tap, FakeClock clock, Signal signal,
            double[] timeCursor, double seconds, Random jitter, Observer observer) {
        byte[] win = new byte[1024];
        double end = timeCursor[0] + seconds;
        double nextFrame = T0 + timeCursor[0];
        while (timeCursor[0] < end) {
            timeCursor[0] += 0.05 + (jitter.nextDouble() - 0.5) * 0.008;
            long last = (long) Math.floor(timeCursor[0] * RATE);
            for (int i = 0; i < 1024; i++) {
                long n = last - 1023 + i;
                double v = n >= 0 ? signal.at(n) : 0.0;
                int q = (int) Math.round(v * 127.0) + 128;
                win[i] = (byte) Math.max(0, Math.min(255, q));
            }
            double captureTime = T0 + timeCursor[0];
            while (nextFrame < captureTime) {
                clock.t = nextFrame;
                observer.frame(tap.latest());
                nextFrame += 1.0 / 60.0;
            }
            clock.t = captureTime;
            tap.addPcm8(win, 1024, RATE * 1000);
            // A duplicate delivery must be ignored.
            tap.addPcm8(win, 1024, RATE * 1000);
        }
    }

    private interface Observer {
        void frame(AudioFeatures f);
    }

    /** Collects beat continuity and the BPM at given checkpoints. */
    private static final class BeatObserver implements Observer {
        double lastBeat = Double.NEGATIVE_INFINITY;
        double lastTime = Double.NEGATIVE_INFINITY;
        boolean monotonic = true;
        float bpmAt8 = Float.NaN;
        double beatAt4 = Double.NaN;
        double beatAt10 = Double.NaN;
        int kicks;
        double lastKick = Double.NaN;
        AudioFeatures last;

        @Override
        public void frame(AudioFeatures f) {
            assertNotNull(f);
            assertEquals(64, f.wave.length);
            assertEquals(16, f.spectrum.length);
            if (f.beat < lastBeat || f.time < lastTime) {
                monotonic = false;
            }
            lastBeat = f.beat;
            lastTime = f.time;
            double rel = f.time - T0;
            if (Float.isNaN(bpmAt8) && rel >= 8.0) {
                bpmAt8 = f.bpm;
            }
            if (Double.isNaN(beatAt4) && rel >= 4.0) {
                beatAt4 = f.beat;
            }
            if (Double.isNaN(beatAt10) && rel >= 10.0) {
                beatAt10 = f.beat;
            }
            if (!Double.isNaN(f.tKick) && !(f.tKick == lastKick)) {
                kicks++;
                lastKick = f.tKick;
            }
            last = f;
        }
    }

    private static void assertTempo(BeatObserver o, double bpm, String label) {
        assertTrue(label + " beat must never decrease", o.monotonic);
        assertTrue(label + " bpm at 8 s was " + o.bpmAt8,
                Math.abs(o.bpmAt8 - bpm) <= 5.0);
        double expectedBeats = 6.0 * bpm / 60.0;
        double beats = o.beatAt10 - o.beatAt4;
        assertTrue(label + " beat advanced " + beats + " in 6 s, expected ~" + expectedBeats,
                Math.abs(beats - expectedBeats) <= 0.15 * expectedBeats + 1.0);
        int expectedKicks = (int) (10.5 * bpm / 60.0);
        assertTrue(label + " kicks detected: " + o.kicks + " of ~" + expectedKicks,
                o.kicks >= expectedKicks - 2);
        assertFalse(label + " should not be silent", o.last.silent);
        assertTrue(label + " bass level " + o.last.bass, o.last.bass05 > 0.05);
        for (float v : o.last.wave) {
            assertTrue(v >= -1f && v <= 1f);
        }
        for (float v : o.last.spectrum) {
            assertTrue(v >= 0f && v <= 1.3f);
        }
    }

    private static BeatObserver runPcm16(double bpm) {
        FakeClock clock = new FakeClock();
        AudioFeatureTap tap = new AudioFeatureTap(clock);
        BeatObserver o = new BeatObserver();
        feedPcm16(tap, clock, clickTrack(bpm, 0.013), new long[] {0}, 11.0, o);
        return o;
    }

    private static BeatObserver runPcm8(double bpm, long seed) {
        FakeClock clock = new FakeClock();
        AudioFeatureTap tap = new AudioFeatureTap(clock);
        BeatObserver o = new BeatObserver();
        feedPcm8(tap, clock, clickTrack(bpm, 0.013), new double[] {0.0}, 11.0, new Random(seed),
                o);
        return o;
    }

    @Test
    public void clickTrack120Pcm16() {
        assertTempo(runPcm16(120.0), 120.0, "pcm16@120");
    }

    @Test
    public void clickTrack120Pcm8() {
        assertTempo(runPcm8(120.0, 1), 120.0, "pcm8@120");
    }

    @Test
    public void clickTrack100IsNotJustTheDefault() {
        assertTempo(runPcm16(100.0), 100.0, "pcm16@100");
        assertTempo(runPcm8(100.0, 7), 100.0, "pcm8@100");
    }

    @Test
    public void silenceHasNoOnsets() {
        FakeClock clock = new FakeClock();
        AudioFeatureTap tap = new AudioFeatureTap(clock);
        Observer none = new Observer() {
            @Override
            public void frame(AudioFeatures f) {
                assertTrue(Double.isNaN(f.tKick) && Double.isNaN(f.tSnare)
                        && Double.isNaN(f.tHat));
            }
        };
        feedPcm16(tap, clock, SILENCE, new long[] {0}, 5.0, none);
        AudioFeatures f = tap.latest();
        assertTrue(f.silent);
        assertEquals(0f, f.bass, 1e-6f);
        assertTrue(Double.isNaN(f.drop));

        FakeClock clock8 = new FakeClock();
        AudioFeatureTap tap8 = new AudioFeatureTap(clock8);
        feedPcm8(tap8, clock8, SILENCE, new double[] {0.0}, 5.0, new Random(3), none);
        AudioFeatures f8 = tap8.latest();
        assertTrue(f8.silent);
        assertEquals(0f, f8.energy, 1e-6f);
    }

    @Test
    public void musicThenSilenceDecaysAndHoldsBeat() {
        FakeClock clock = new FakeClock();
        AudioFeatureTap tap = new AudioFeatureTap(clock);
        long[] cursor = {0};
        BeatObserver o = new BeatObserver();
        feedPcm16(tap, clock, clickTrack(120.0, 0.013), cursor, 6.0, o);
        final double silenceStart = clock.t;
        final double[] kickAtSilence = {tap.latest().tKick};
        Observer noNewOnsets = new Observer() {
            @Override
            public void frame(AudioFeatures f) {
                if (f.time > silenceStart + 0.2) {
                    assertEquals(kickAtSilence[0], f.tKick, 0.0);
                }
            }
        };
        feedPcm16(tap, clock, SILENCE, cursor, 1.2, noNewOnsets);
        AudioFeatures after = tap.latest();
        assertTrue(after.silent);
        assertTrue("bass " + after.bass, after.bass < 0.02f);
        assertTrue("spectrum " + after.spectrum[3], after.spectrum[3] < 0.02f);
        // Beat free-runs for 8 s of silence, then holds.
        feedPcm16(tap, clock, SILENCE, cursor, 8.0, noNewOnsets);
        double b1 = tap.latest().beat;
        feedPcm16(tap, clock, SILENCE, cursor, 2.0, noNewOnsets);
        double b2 = tap.latest().beat;
        assertTrue("beat should advance during the first 8 s", b1 > o.lastBeat + 10);
        assertEquals(b1, b2, 1e-9);
    }

    /** 16 s groove, 10 s breakdown (pad + rising highs, no kick), then the groove returns. */
    private static Signal breakdownTrack() {
        final double period = 0.5;
        return new Signal() {
            @Override
            public double at(long n) {
                double t = n / (double) RATE;
                boolean breakdown = t >= 16.0 && t < 26.0;
                double v = 0.0;
                if (!breakdown) {
                    double kt = t - 0.013;
                    if (kt >= 0) {
                        v += kick(kt - Math.floor(kt / period) * period, n);
                    }
                    v += 0.25 * Math.sin(2 * Math.PI * 55.0 * t);
                    double ht = t - 0.25;
                    if (ht >= 0) {
                        double since = ht - Math.floor(ht / 0.25) * 0.25;
                        v += 0.15 * (noise(n) - noise(n - 1)) * Math.exp(-since / 0.015);
                    }
                    v += 0.05 * Math.sin(2 * Math.PI * 330.0 * t);
                } else {
                    double rise = (t - 16.0) / 10.0;
                    v += 0.05 * Math.sin(2 * Math.PI * 330.0 * t);
                    v += 0.12 * rise * rise * (noise(n) - noise(n - 1));
                }
                return v;
            }
        };
    }

    private static final class DropObserver implements Observer {
        float maxRiser;
        int phraseBefore = Integer.MIN_VALUE;
        int lastBar = Integer.MIN_VALUE;
        boolean barMonotonic = true;
        AudioFeatures last;

        @Override
        public void frame(AudioFeatures f) {
            double rel = f.time - T0;
            if (rel > 16.0 && rel < 26.0) {
                maxRiser = Math.max(maxRiser, f.riser);
            }
            if (rel < 25.5) {
                phraseBefore = f.phrase;
                assertTrue("no drop before the groove returns", Double.isNaN(f.drop));
            }
            if (f.bar < lastBar) {
                barMonotonic = false;
            }
            lastBar = f.bar;
            last = f;
        }
    }

    private static void assertDrop(DropObserver o, String label) {
        double dropRel = o.last.drop - T0;
        assertTrue(label + " drop at " + dropRel, dropRel >= 25.9 && dropRel <= 27.0);
        assertTrue(label + " riser " + o.maxRiser, o.maxRiser > 0.3f);
        assertTrue(label + " phrase re-anchored", o.last.phrase > o.phraseBefore);
        assertTrue(label + " bar index must not decrease", o.barMonotonic);
        assertTrue(label + " phrasePos " + o.last.phrasePos + " drop " + dropRel + " now "
                        + (o.last.time - T0) + " beat " + o.last.beat + " bpm " + o.last.bpm
                        + " bar " + o.last.bar + " phrase " + o.last.phrase,
                o.last.phrasePos < (o.last.time - o.last.drop) + 0.5);
    }

    @Test
    public void breakdownThenDropIsDetectedPcm16() {
        FakeClock clock = new FakeClock();
        AudioFeatureTap tap = new AudioFeatureTap(clock);
        DropObserver o = new DropObserver();
        feedPcm16(tap, clock, breakdownTrack(), new long[] {0}, 30.0, o);
        assertDrop(o, "pcm16");
    }

    @Test
    public void breakdownThenDropIsDetectedPcm8() {
        FakeClock clock = new FakeClock();
        AudioFeatureTap tap = new AudioFeatureTap(clock);
        DropObserver o = new DropObserver();
        feedPcm8(tap, clock, breakdownTrack(), new double[] {0.0}, 30.0, new Random(5), o);
        assertDrop(o, "pcm8");
    }

    @Test
    public void latestBeforeAnyInputIsSilentAndHeld() {
        FakeClock clock = new FakeClock();
        AudioFeatureTap tap = new AudioFeatureTap(clock);
        AudioFeatures a = tap.latest();
        clock.t += 1.0;
        AudioFeatures b = tap.latest();
        assertTrue(a.silent && b.silent);
        assertEquals(120f, a.bpm, 0f);
        assertEquals(a.beat, b.beat, 0.0);
        assertTrue(Double.isNaN(a.tKick) && Double.isNaN(a.drop));
    }

    // ---- additions: band balance, brightness, onset tempo, pre-gain volume ----

    private static final class LastObserver implements Observer {
        AudioFeatures last;

        @Override
        public void frame(AudioFeatures f) {
            last = f;
        }
    }

    private static AudioFeatures runSignal(Signal sig, double seconds) {
        FakeClock clock = new FakeClock();
        AudioFeatureTap tap = new AudioFeatureTap(clock);
        LastObserver o = new LastObserver();
        feedPcm16(tap, clock, sig, new long[] {0}, seconds, o);
        return o.last;
    }

    private static Signal sine(final double hz, final double amp) {
        return new Signal() {
            @Override
            public double at(long n) {
                return amp * Math.sin(2 * Math.PI * hz * n / RATE) * (0.8 + 0.2 * Math.sin(n / (double) RATE * 3));
            }
        };
    }

    private static Signal gain(final Signal s, final double g) {
        return new Signal() {
            @Override
            public double at(long n) {
                return g * s.at(n);
            }
        };
    }

    @Test
    public void bandBalanceAndBrightnessTellBassFromTreble() {
        AudioFeatures bass = runSignal(sine(80, 0.5), 6.0), treble = runSignal(sine(6000, 0.5), 6.0);
        assertTrue("bass balance " + bass.balanceBass, bass.balanceBass > 0.7f && bass.balanceHigh < 0.15f);
        assertTrue("treble balance " + treble.balanceHigh, treble.balanceHigh > 0.7f && treble.balanceBass < 0.15f);
        assertEquals(1f, bass.balanceBass + bass.balanceMid + bass.balanceHigh, 1e-4f);
        assertTrue("brightness " + bass.brightness + " vs " + treble.brightness,
                bass.brightness < 0.3f && treble.brightness > 0.6f);
    }

    @Test
    public void onsetTempoFindsClickTempoWithConfidence() {
        for (double bpm : new double[] {90, 140}) {
            AudioFeatures f = runSignal(clickTrack(bpm, 0.013), 12.0);
            assertTrue(bpm + " bpm read as " + f.tempo, Math.abs(f.tempo - bpm) <= 3.0);
            assertTrue(bpm + " bpm confidence " + f.tempoConfidence, f.tempoConfidence > 0.6f);
        }
    }

    @Test
    public void onsetTempoUnitCases() {
        OnsetTempo t = new OnsetTempo();
        for (int i = 0; i < 40; i++) {           // 70 bpm ballad: kick every other beat, hat on every beat
            double at = i * 60.0 / 70;
            t.add(at);
            t.update(at);
        }
        assertEquals(70f, t.bpm, 3f);
        // onsets stop: the confidence decays and the tempo becomes unknown
        for (int k = 1; k <= 60; k++) t.update(40 * 60.0 / 70 + k * 0.25);
        assertEquals(0f, t.bpm, 0f);
        assertTrue(t.confidence < OnsetTempo.UNKNOWN);
        // onsets without a steady pulse (random times): never confident, tempo unknown
        OnsetTempo r = new OnsetTempo();
        Random rnd = new Random(7);
        double at = 0;
        int known = 0;
        for (int i = 0; i < 120; i++) {
            at += 0.1 + rnd.nextDouble() * 0.6;
            r.add(at);
            r.update(at);
            if (r.bpm > 0f) known++;
        }
        assertTrue("random onsets read a tempo " + known + " times", known <= 6);
    }

    // Pre-gain levels measured on a TV's built-in mic: quiet room -86..-90 dBFS, music -68..-73 dBFS. The capture's
    // automatic gain then raises the room by ~40 dB and the music by ~50 dB before the analyser.

    /** Per-chunk linear gain applied before the tap (the capture's automatic gain), as a function of seconds. */
    private interface GainCurve {
        double at(double seconds);
    }

    /** Like feedPcm16, but the samples are raised by {@code gain} first and the tap is told that gain. */
    private static void feedGained(AudioFeatureTap tap, FakeClock clock, Signal signal, GainCurve gain,
            long[] sampleCursor, double seconds, Observer observer) {
        int chunk = RATE / 100;
        short[] buf = new short[chunk];
        int chunks = (int) Math.round(seconds * 100);
        double nextFrame = clock.t;
        for (int c = 0; c < chunks; c++) {
            double g = gain.at(sampleCursor[0] / (double) RATE);
            for (int i = 0; i < chunk; i++) {
                double v = g * signal.at(sampleCursor[0]++);
                buf[i] = (short) Math.max(-32768, Math.min(32767, Math.round(v * 32767)));
            }
            clock.t = T0 + sampleCursor[0] / (double) RATE;
            tap.addPcm16(buf, chunk, RATE, (float) g);
            while (clock.t >= nextFrame) {
                observer.frame(tap.latest());
                nextFrame += 1.0 / 60.0;
            }
        }
    }

    private static GainCurve constant(final double g) {
        return new GainCurve() {
            @Override
            public double at(double seconds) {
                return g;
            }
        };
    }

    /** {@code s} scaled to an RMS of {@code dbfs} (measured over 4 s). */
    private static Signal atDb(final Signal s, double dbfs) {
        double sq = 0;
        int n = 4 * RATE;
        for (int i = 0; i < n; i++) {
            double v = s.at(i);
            sq += v * v;
        }
        return gain(s, Math.pow(10, dbfs / 20) / Math.sqrt(sq / n));
    }

    private static Signal noiseSignal() {
        return new Signal() {
            @Override
            public double at(long n) {
                return noise(n);
            }
        };
    }

    private static Signal music() {
        return new Signal() {
            final Signal c = clickTrack(120, 0.013);

            @Override
            public double at(long n) {
                return 0.6 * c.at(n) + 0.25 * Math.sin(2 * Math.PI * 330 * n / RATE);
            }
        };
    }

    private static Signal sum(final Signal a, final Signal b) {
        return new Signal() {
            @Override
            public double at(long n) {
                return a.at(n) + b.at(n);
            }
        };
    }

    /** Room for {@code roomSeconds}, then room plus music; the gain curve sees the switch time. */
    private static AudioFeatures roomThenMusic(double roomDb, double musicDb, double roomGain, double musicGain,
            double roomSeconds, double musicSeconds, float[] roomVolume) {
        final Signal room = atDb(noiseSignal(), roomDb), both = sum(room, atDb(music(), musicDb));
        final long switchAt = (long) (roomSeconds * RATE);
        Signal sig = new Signal() {
            @Override
            public double at(long n) {
                return n < switchAt ? room.at(n) : both.at(n);
            }
        };
        FakeClock clock = new FakeClock();
        AudioFeatureTap tap = new AudioFeatureTap(clock);
        LastObserver o = new LastObserver();
        long[] cur = {0};
        feedGained(tap, clock, sig, constant(roomGain), cur, roomSeconds, o);
        if (roomVolume != null) roomVolume[0] = o.last.volume;
        feedGained(tap, clock, sig, constant(musicGain), cur, musicSeconds, o);
        return o.last;
    }

    @Test
    public void volumeFollowsLevelBeforeTheAutoGain() {
        float[] room = new float[1];
        // TV mic: quiet room -88 dBFS raised by 40 dB, music -70 dBFS raised by 52 dB (both well up in the analyser)
        AudioFeatures tv = roomThenMusic(-88, -70, 100, 400, 12, 8, room);
        assertTrue("quiet room " + room[0], room[0] < 0.05f);
        assertTrue("normal music " + tv.volume, tv.volume >= 0.3f);
        // a louder input that no gain raised reads louder, although the gained quiet one reached the analyser louder
        AudioFeatures loud = roomThenMusic(-88, -56, 1, 1, 12, 8, null);
        assertTrue("volume " + loud.volume + " vs " + tv.volume, loud.volume > tv.volume + 0.2f);
        // the auto gain evens the band levels out, the volume does not
        assertEquals(loud.bass05, tv.bass05, 0.25f);
        // the quiet end of the TV's music still wakes the music gate (MusicPresence.Gate.WAKE_VOL 0.2)
        AudioFeatures soft = roomThenMusic(-86, -73, 100, 400, 12, 8, null);
        assertTrue("soft music " + soft.volume, soft.volume > 0.25f);
        float sil = runSignal(SILENCE, 4.0).volume;
        assertTrue("silence " + sil, sil < 0.01f);
    }

    @Test
    public void musicFromTheStartStillReadsAsMusic() {
        // the app opens while the TV's music already plays: the floor is assumed at most FLOOR_SEED_MAX
        AudioFeatures f = roomThenMusic(-88, -70, 400, 400, 0.01, 12, null);
        assertTrue("music from the start " + f.volume, f.volume >= 0.3f);
    }

    @Test
    public void continuousMusicKeepsItsVolume() {
        AudioFeatures f = roomThenMusic(-88, -70, 100, 400, 12, 90, null);
        assertTrue("after 90 s of music " + f.volume, f.volume >= 0.3f);
    }

    @Test
    public void aNoisyRoomWithStrayOnsetsIsLearntAsTheFloor() {
        // a phone in a noisy room (-60 dBFS, far over the assumed -84) with a thump every 2.5 s (and stray noise onsets):
        // rhythm onsets keep arriving, always one within 3 s, but too few to count as music, so the floor rises to the
        // room (it held still for as long as anything ran, before)
        final Signal room = atDb(noiseSignal(), -60);
        final Signal thumps = gain(clickTrack(60 / 2.5, 0.4), 0.004);
        Signal sig = sum(room, thumps);
        FakeClock clock = new FakeClock();
        AudioFeatureTap tap = new AudioFeatureTap(clock);
        LastObserver o = new LastObserver();
        long[] cur = {0};
        final int[] onsets = {0};
        final double[] seen = {Double.NaN};
        Observer count = new Observer() {
            @Override
            public void frame(AudioFeatures f) {
                o.frame(f);
                double hit = Math.max(Double.isNaN(f.tKick) ? -1 : f.tKick, Double.isNaN(f.tSnare) ? -1 : f.tSnare);
                if (hit > 0 && hit != seen[0]) {
                    seen[0] = hit;
                    onsets[0]++;
                }
            }
        };
        feedGained(tap, clock, sig, constant(4), cur, 10, count);
        assertTrue("room reads loud at first " + o.last.volume, o.last.volume > 0.5f);
        feedGained(tap, clock, sig, constant(4), cur, 120, count);
        assertTrue("stray onsets " + onsets[0], onsets[0] > 20);
        assertTrue("noisy room after 130 s " + o.last.volume, o.last.volume < 0.1f);
    }

    @Test
    public void roomNoiseIsNotLoudAfterTheMicOpens() {
        // the mic's first frames are near-silent, then a fridge / fan hum swells and dips around -88 dBFS with soft
        // thumps (raised by 40 dB); then music at about -70 dBFS (raised by 52 dB); then the hum again
        final Signal click = clickTrack(120, 0.013);
        final double warm = 0.3 * RATE, hum1 = warm + 25.0 * RATE, mus = hum1 + 8.0 * RATE;
        final double humScale = 0.0028, musicScale = 0.00355;
        Signal room = new Signal() {
            @Override
            public double at(long n) {
                double sec = n / (double) RATE;
                if (n < warm) return 0.0000003 * noise(n);
                double fade = Math.min(1.0, Math.pow(10, (sec - 6.3) / 1.5));   // the mic fades in over ~6 s
                double hum = 0.025 * (1.0 + 0.6 * Math.sin(2 * Math.PI * 0.3 * sec)) * noise(n)
                        + 0.2 * click.at(n * 3 / 5) * 0.1;
                if (n >= hum1 && n < mus) {
                    return musicScale * (0.6 * 0.4 * click.at(n) + 0.25 * 0.4 * Math.sin(2 * Math.PI * 330 * n / RATE));
                }
                return humScale * hum * fade;
            }
        };
        GainCurve autoGain = new GainCurve() {
            @Override
            public double at(double sec) {
                return sec * RATE >= hum1 && sec * RATE < mus ? 400 : 100;
            }
        };
        FakeClock clock = new FakeClock();
        AudioFeatureTap tap = new AudioFeatureTap(clock);
        LastObserver o = new LastObserver();
        long[] cur = {0};
        feedGained(tap, clock, room, autoGain, cur, 25.3, o);
        assertTrue("hum volume " + o.last.volume, o.last.volume < 0.1f);
        feedGained(tap, clock, room, autoGain, cur, 8.0, o);
        assertTrue("music volume " + o.last.volume, o.last.volume >= 0.3f);
        feedGained(tap, clock, room, autoGain, cur, 8.0, o);
        assertTrue("hum again " + o.last.volume, o.last.volume < 0.1f);
    }

    @Test
    public void clocksContinueSmoothlyAfterAPause() {
        // the app pauses for a minute (no audio, no frames), then music and frames return: beat and music clock must
        // neither jump ahead by the pause nor freeze until the analyser catches up
        FakeClock clock = new FakeClock();
        AudioFeatureTap tap = new AudioFeatureTap(clock);
        long[] cur = {0};
        LastObserver before = new LastObserver();
        feedPcm16(tap, clock, clickTrack(120.0, 0.013), cur, 6.0, before);
        final double beat0 = before.last.beat, mc0 = before.last.musicClock;
        cur[0] += 60L * RATE;   // the pause
        final double[] firstBeat = {Double.NaN}, firstMc = {Double.NaN};
        final AudioFeatures[] last = {null};
        final boolean[] monotonic = {true};
        Observer after = new Observer() {
            @Override
            public void frame(AudioFeatures f) {
                if (Double.isNaN(firstBeat[0])) {
                    firstBeat[0] = f.beat;
                    firstMc[0] = f.musicClock;
                }
                if (last[0] != null && (f.beat < last[0].beat || f.musicClock < last[0].musicClock)) monotonic[0] = false;
                last[0] = f;
            }
        };
        feedPcm16(tap, clock, clickTrack(120.0, 0.013), cur, 4.0, after);
        assertTrue("monotonic", monotonic[0]);
        assertTrue("beat jumped " + (firstBeat[0] - beat0), firstBeat[0] - beat0 < 1.5);
        assertTrue("music clock jumped " + (firstMc[0] - mc0), firstMc[0] - mc0 < 0.5);
        assertTrue("beat froze: " + (last[0].beat - firstBeat[0]), last[0].beat - firstBeat[0] > 5.0);
        assertTrue("music clock froze: " + (last[0].musicClock - firstMc[0]), last[0].musicClock - firstMc[0] > 2.0);
    }
}
