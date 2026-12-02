package com.example.projectm.visualizer;

/**
 * Diagnostics only (adb shell setprop debug.projectmtv.testsignal 1): a synthetic 124 bpm dance loop that
 * replaces the microphone samples, so styles can be checked and profiled "with music" without a speaker.
 * 40-bar cycle (~77 s): bars 0-15 full (kick, bass, snare, hats), 16-19 breakdown (pad + rising hats), 20-27
 * full again (the drop), 28-39 almost silent (a faint pad, ~23 s). Deterministic, generated per block from a sample counter.
 */
final class TestSignal {
    private final int rate;
    private long n;
    private int seed = 12345;

    TestSignal(int rate) {
        this.rate = rate;
    }

    private float noise() {
        seed = seed * 1664525 + 1013904223;
        return ((seed >>> 8) & 0xffff) / 32768f - 1f;
    }

    void fill(short[] out, int count) {
        double spb = 60.0 / 124.0;
        for (int i = 0; i < count; i++, n++) {
            double t = n / (double) rate;
            double beat = t / spb;
            int bi = (int) Math.floor(beat);
            double bf = (beat - bi) * spb;                 // seconds since the beat
            int bar = (bi / 4) % 40;
            boolean full = bar < 16 || (bar >= 20 && bar < 28);
            boolean brk = bar >= 16 && bar < 20;
            boolean quiet = bar >= 28;
            double s = 0;
            if (full) {
                double f = 45 + 75 * Math.exp(-bf * 30);   // kick: pitch sweep 120 -> 45 Hz
                s += 0.9 * Math.sin(2 * Math.PI * f * bf) * Math.exp(-bf * 7);
                double off = ((beat + 0.5) % 1.0) * spb;    // bass on the off-beat
                double bassF = 55 * ((bar % 4) == 3 ? 1.335 : 1.0);
                s += 0.35 * Math.signum(Math.sin(2 * Math.PI * bassF * t)) * Math.exp(-off * 4) * 0.6;
                if (bi % 2 == 1) s += 0.35 * (noise() * 0.7 + 0.3 * Math.sin(2 * Math.PI * 190 * bf)) * Math.exp(-bf * 14);
            }
            if (full || brk) {                              // hats on the 8ths (high-passed noise)
                double e8 = beat * 2, f8 = (e8 - Math.floor(e8)) * spb / 2;
                float a = noise(), b = noise();
                double amp = brk ? 0.08 + 0.12 * ((bar - 16) * 4 + (beat % 4)) / 16 : 0.14;
                s += amp * (a - b) * Math.exp(-f8 * 60);
            }
            double pad = (brk ? 0.12 : quiet ? 0.006 : 0.05)
                    * (Math.sin(2 * Math.PI * 220 * t) + 0.6 * Math.sin(2 * Math.PI * 277.2 * t) + 0.5 * Math.sin(2 * Math.PI * 329.6 * t));
            s += pad;
            out[i] = (short) Math.max(-32767, Math.min(32767, s * 14000));
        }
    }
}
