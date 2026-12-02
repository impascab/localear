package nl.neerdael.projectm.core.audio;

/**
 * Immutable snapshot of the audio analysis, produced by {@link AudioFeatureTap#latest()}.
 *
 * Times ({@link #time}, {@link #tKick}, {@link #drop}, ...) are monotonic seconds on the
 * {@link AudioFeatureTap#now()} clock. Onset/drop times are {@code NaN} until the first event.
 * The arrays are private copies owned by this snapshot; callers must not modify them.
 */
public final class AudioFeatures {
    /** Adaptively normalised band levels, 0..~1.2. */
    public final float bass, mid, high;
    /** Monotonic seconds of the last kick / snare / hat onset; NaN if none yet. */
    public final double tKick, tSnare, tHat;
    /** Continuous beat count; never decreases. */
    public final double beat;
    /** Seconds into the current 4/4 bar. */
    public final float barTime;
    /** Bar index; phrase = 16-bar block, re-anchored on detected drops. */
    public final int bar, phrase;
    /** 0..1 rising highs during a breakdown. */
    public final float riser;
    /** 0..1 hat+snare onset rate over 2 s. */
    public final float busy;
    /** 0..1 smoothed overall energy. */
    public final float energy;
    /** Integral of {@link #busy} over time (seconds). */
    public final float busyInt;
    /** 0.5 s averages of bass and high. */
    public final float bass05, high05;
    /** Seconds into the current phrase. */
    public final float phrasePos;
    /** Monotonic seconds of the last detected drop; NaN if none. */
    public final double drop;
    /** Music clock: advances at 0.6..~1.8x real time with energy; 0.6x when silent. */
    public final double musicClock;
    /** 64 samples, -1..1, aligned on a rising zero crossing. */
    public final float[] wave;
    /** 16 log-spaced bands from 40 Hz to 16 kHz, 0..~1.3. */
    public final float[] spectrum;
    public final boolean silent;
    public final float bpm;
    /**
     * Band balance from the raw spectrum (before the per-band adaptive gain), ~3 s smoothing: shares 0..1 of the
     * bass (40-180 Hz), mid (180-2000 Hz) and treble (2-16 kHz) amplitude, pink-noise weighted (pink noise gives
     * 1/3 each), summing to 1. A bass-heavy song and a bright acoustic one give opposite readings.
     */
    public final float balanceBass, balanceMid, balanceHigh;
    /** Spectral centroid on the log-frequency axis 40 Hz..16 kHz, 0..1 (pink noise .5), ~2 s smoothing. */
    public final float brightness;
    /** Tempo from the onset times (BPM 70..180; 0 = unknown) and its confidence 0..1. */
    public final float tempo, tempoConfidence;
    /** Loudness before the automatic gain, over the room's noise floor, 0..1, ~2 s smoothing. */
    public final float volume;
    /** Monotonic seconds of this snapshot. */
    public final double time;

    AudioFeatures(AudioState s, double time, double beat, double musicClock, boolean silent,
            float levelScale) {
        this.time = time;
        this.beat = beat;
        this.musicClock = musicClock;
        this.silent = silent;
        float bpmV = s.bpm > 1f ? s.bpm : 120f;
        this.bpm = bpmV;
        double secPerBeat = 60.0 / bpmV;
        double rel = beat - s.anchorBeat;
        double barFloor = Math.floor(rel / 4.0);
        double phraseFloor = Math.floor(rel / 64.0);
        this.bar = s.barBase + (int) barFloor;
        this.barTime = (float) ((rel - 4.0 * barFloor) * secPerBeat);
        this.phrase = s.phraseBase + (int) phraseFloor;
        this.phrasePos = (float) ((rel - 64.0 * phraseFloor) * secPerBeat);
        this.bass = s.bass * levelScale;
        this.mid = s.mid * levelScale;
        this.high = s.high * levelScale;
        this.tKick = s.tKick;
        this.tSnare = s.tSnare;
        this.tHat = s.tHat;
        this.riser = s.riser * levelScale;
        this.busy = s.busy * levelScale;
        this.energy = s.energy * levelScale;
        this.busyInt = s.busyInt;
        this.bass05 = s.bass05 * levelScale;
        this.high05 = s.high05 * levelScale;
        this.drop = s.drop;
        this.balanceBass = s.balBass;
        this.balanceMid = s.balMid;
        this.balanceHigh = s.balHigh;
        this.brightness = s.brightness;
        this.tempo = s.tempo;
        this.tempoConfidence = s.tempoConf;
        this.volume = s.volume * levelScale;
        float[] w = new float[AudioState.WAVE_SIZE];
        for (int i = 0; i < w.length; i++) {
            w[i] = s.wave[i] * levelScale;
        }
        this.wave = w;
        float[] sp = new float[AudioState.SPECTRUM_BANDS];
        for (int i = 0; i < sp.length; i++) {
            sp[i] = s.spectrum[i] * levelScale;
        }
        this.spectrum = sp;
    }
}
