package nl.neerdael.projectm.core.audio;

/** Mutable, preallocated analysis state; copied between threads under a lock, never exposed. */
final class AudioState {
    static final int WAVE_SIZE = 64;
    static final int SPECTRUM_BANDS = 16;

    float bass;
    float mid;
    float high;
    double tKick = Double.NaN;
    double tSnare = Double.NaN;
    double tHat = Double.NaN;
    double beat;
    float bpm = 120f;
    /** Beat index (integer) where bar 0 / phrase 0 of the current anchoring start. */
    long anchorBeat;
    int barBase;
    int phraseBase;
    float riser;
    float busy;
    float energy;
    float busyInt;
    float bass05;
    float high05;
    double drop = Double.NaN;
    /** Band balance (shares of bass / mid / treble, sum 1), brightness, onset tempo + confidence, pre-gain volume. */
    float balBass = 1f / 3f, balMid = 1f / 3f, balHigh = 1f / 3f;
    float brightness = 0.5f;
    float tempo, tempoConf;
    /** -1 = unknown until the analyzer measures it. */
    float volume = -1f;
    double musicClock;
    float mcRate = 0.6f;
    final float[] wave = new float[WAVE_SIZE];
    final float[] spectrum = new float[SPECTRUM_BANDS];
    boolean silent = true;
    /** Seconds of continuous silence at {@link #time}; huge before any audio arrived. */
    double silentFor = 1e9;
    double time;
    boolean valid;

    void copyFrom(AudioState o) {
        bass = o.bass;
        mid = o.mid;
        high = o.high;
        tKick = o.tKick;
        tSnare = o.tSnare;
        tHat = o.tHat;
        beat = o.beat;
        bpm = o.bpm;
        anchorBeat = o.anchorBeat;
        barBase = o.barBase;
        phraseBase = o.phraseBase;
        riser = o.riser;
        busy = o.busy;
        energy = o.energy;
        busyInt = o.busyInt;
        bass05 = o.bass05;
        high05 = o.high05;
        drop = o.drop;
        balBass = o.balBass;
        balMid = o.balMid;
        balHigh = o.balHigh;
        brightness = o.brightness;
        tempo = o.tempo;
        tempoConf = o.tempoConf;
        volume = o.volume;
        musicClock = o.musicClock;
        mcRate = o.mcRate;
        System.arraycopy(o.wave, 0, wave, 0, WAVE_SIZE);
        System.arraycopy(o.spectrum, 0, spectrum, 0, SPECTRUM_BANDS);
        silent = o.silent;
        silentFor = o.silentFor;
        time = o.time;
        valid = o.valid;
    }
}
