package com.example.projectm.visualizer;

/** Match the engine's existing 8-bit unsigned mono input without changing the core API. */
final class PcmWaveform {
    private PcmWaveform() {}
    static void convert(short[] pcm, byte[] waveform, int count) {
        for (int i = 0; i < count; i++) waveform[i] = (byte) ((pcm[i] >> 8) + 128);
    }

    /**
     * Automatic gain with a noise gate, applied to the 16-bit PCM before projectM's 8-bit
     * conversion and our styles' analyser. A TV's built-in microphone delivers music at about
     * -65 dBFS over a -80 dBFS floor: the plain {@code >> 8} turns that into a flat line.
     * <ul>
     * <li>The noise floor is a slow minimum tracker of the block RMS (drops at once, rises ~0.08 dB/s).</li>
     * <li>Full gain (up to {@link #MAX_GAIN}, +60 dB, bringing the recent peak to half scale) only
     * when the signal is at least {@link #GATE_OPEN_DB} above the floor; below {@link #GATE_SHUT_DB}
     * the gain keeps the floor under one 8-bit step, so silence stays near 0; in between it blends.</li>
     * <li>Gain falls fast (no clipping) and rises slowly; a tanh soft limiter catches overshoot.</li>
     * <li>Loud inputs (peak at or above half scale) pass unchanged.</li>
     * </ul>
     */
    static final class Gain {
        static final float MAX_GAIN = 1024f;
        static final float GATE_SHUT_DB = 6f;
        static final float GATE_OPEN_DB = 10f;

        /** Mic sensitivity setting: how picky the gate is about what counts as music. */
        static final String[] SENSITIVITY_LABELS = {"Low", "Auto", "High", "Max"};
        static final int SENSITIVITY_AUTO = 1;
        // per level: gate shut dB, gate open dB (above the learned room noise), gain ceiling
        private static final float[] SHUT_DB = {12f, GATE_SHUT_DB, 1f, 0f};
        private static final float[] OPEN_DB = {16f, GATE_OPEN_DB, 5f, 0f};
        private static final float[] CEILING = {256f, MAX_GAIN, MAX_GAIN, MAX_GAIN};
        private static final int MAX = 3;   // gate always open
        /** Chosen in Settings; read by every capture (mic and TV playback) on each block. */
        static volatile int sensitivity = SENSITIVITY_AUTO;

        static int clampSensitivity(int level) {
            return level < 0 || level > MAX ? SENSITIVITY_AUTO : level;
        }
        private static final float TARGET = 0.5f * 32767f;
        private static final float QUIET_FLOOR = 128f;  // floor x gain stays below half an 8-bit step
        /**
         * Largest noise floor assumed from the first block: -70 dBFS (RMS ~10 of 32767). Quiet rooms
         * read lower (a TV mic: -86..-90 dBFS); music heard from the start must not become the floor.
         */
        static final float FLOOR_SEED_MAX = (float) (32767 * Math.pow(10, -70 / 20.0));
        private float peakEnv = TARGET;
        private float rmsEnv = TARGET;
        private float floor = -1f;
        private float gain = 1f;

        float gain() {
            return gain;
        }

        float noiseFloor() {
            return floor;
        }

        /** Gained 16-bit PCM into {@code out} (may be the same array as {@code pcm}). */
        void apply(short[] pcm, short[] out, int count) {
            if (count <= 0) return;
            long sq = 0;
            int peak = 0;
            for (int i = 0; i < count; i++) {
                int v = pcm[i];
                sq += (long) v * v;
                peak = Math.max(peak, Math.abs(v));
            }
            float rms = (float) Math.sqrt(sq / (double) count);
            peakEnv = peak > peakEnv ? peak : peakEnv * 0.977f + peak * 0.023f;
            rmsEnv = rms > rmsEnv ? rmsEnv * 0.5f + rms * 0.5f : rmsEnv * 0.95f + rms * 0.05f;
            // The first block may already be music (the app opened while it plays): the room is
            // assumed at most FLOOR_SEED_MAX, a quieter room is learnt at once (the floor drops at once)
            floor = floor < 0 ? Math.max(1f, Math.min(rms, FLOOR_SEED_MAX))
                    : Math.max(1f, Math.min(floor * 1.0002f, Math.max(rms, 1f)));

            int level = clampSensitivity(sensitivity);
            float full = clamp(TARGET / Math.max(peakEnv, 1f), 1f, CEILING[level]);
            float quiet = clamp(QUIET_FLOOR / floor, 1f, full);
            float snrDb = (float) (20 * Math.log10(Math.max(rmsEnv, 1f) / floor));
            float open = level == MAX ? 1f
                    : clamp((snrDb - SHUT_DB[level]) / (OPEN_DB[level] - SHUT_DB[level]), 0f, 1f);
            // blend in dB between the gated and the full gain
            float target = (float) Math.exp(Math.log(quiet) + open * (Math.log(full) - Math.log(quiet)));
            gain = target < gain ? target : gain + (target - gain) * 0.02f;  // fast down, slow up

            if (gain <= 1.0001f) {
                if (out != pcm) System.arraycopy(pcm, 0, out, 0, count);
                return;
            }
            for (int i = 0; i < count; i++) {
                float x = pcm[i] * gain / 32767f;
                // linear below 0.5, tanh knee above: overshoot never clips
                float y = Math.abs(x) <= 0.5f ? x : Math.signum(x) * (0.5f + 0.5f * (float) Math.tanh((Math.abs(x) - 0.5f) / 0.5f));
                out[i] = (short) Math.round(y * 32767f);
            }
        }

        /** Gain, then the plain 8-bit conversion. */
        void convert(short[] pcm, byte[] waveform, int count) {
            short[] gained = new short[count];
            apply(pcm, gained, count);
            PcmWaveform.convert(gained, waveform, count);
        }

        private static float clamp(float v, float lo, float hi) {
            return Math.max(lo, Math.min(hi, v));
        }
    }
}
