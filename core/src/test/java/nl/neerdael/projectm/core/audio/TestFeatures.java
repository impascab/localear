package nl.neerdael.projectm.core.audio;

/** Test-only factory for {@link AudioFeatures} snapshots (the constructor is package-private). */
public final class TestFeatures {
    private TestFeatures() {}

    /** energy/bass/busy levels, the last kick / hat onset times (NaN = none) and the silent flag, at time t. */
    public static AudioFeatures make(double t, float energy, float bass, float busy, double tKick, double tHat,
            boolean silent) {
        AudioState s = new AudioState();
        s.energy = energy;
        s.bass = bass;
        s.bass05 = bass;
        s.busy = busy;
        s.tKick = tKick;
        s.tHat = tHat;
        s.silent = silent;
        s.time = t;
        return new AudioFeatures(s, t, 0, t, silent, 1f);
    }

    /** As {@link #make} with the mid and high band levels too. */
    public static AudioFeatures make(double t, float energy, float bass, float mid, float high, float busy, double tKick,
            double tHat, boolean silent) {
        AudioState s = new AudioState();
        s.energy = energy;
        s.bass = bass;
        s.bass05 = bass;
        s.mid = mid;
        s.high = high;
        s.high05 = high;
        s.busy = busy;
        s.tKick = tKick;
        s.tHat = tHat;
        s.silent = silent;
        s.time = t;
        return new AudioFeatures(s, t, 0, t, silent, 1f);
    }

    /** Builder for snapshots with any field set (the analysis additions included). */
    public static Builder at(double t) {
        return new Builder(t);
    }

    public static final class Builder {
        private final AudioState s = new AudioState();
        private final double t;

        Builder(double t) {
            this.t = t;
            s.time = t;
            s.silent = false;
        }

        public Builder energy(float v) { s.energy = v; return this; }
        public Builder bands(float bass, float mid, float high) {
            s.bass = bass; s.bass05 = bass; s.mid = mid; s.high = high; s.high05 = high; return this;
        }
        public Builder busy(float v) { s.busy = v; return this; }
        public Builder onsets(double tKick, double tSnare, double tHat) {
            s.tKick = tKick; s.tSnare = tSnare; s.tHat = tHat; return this;
        }
        public Builder drop(double tDrop) { s.drop = tDrop; return this; }
        public Builder balance(float bass, float mid, float high) {
            s.balBass = bass; s.balMid = mid; s.balHigh = high; return this;
        }
        public Builder brightness(float v) { s.brightness = v; return this; }
        public Builder tempo(float bpm, float confidence) { s.tempo = bpm; s.tempoConf = confidence; return this; }
        public Builder volume(float v) { s.volume = v; return this; }
        public Builder silent(boolean v) { s.silent = v; return this; }

        public AudioFeatures build() {
            return new AudioFeatures(s, t, 0, t, s.silent, 1f);
        }
    }
}
