package nl.neerdael.projectm.core.audio;

import java.util.Arrays;

/**
 * Frame-by-frame feature extraction shared by the streaming and windowed input paths. Owned by
 * {@link AudioFeatureTap}, which serialises calls; performs no allocations after construction.
 */
final class AudioAnalyzer {
    static final int FFT_SIZE = 2048;
    private static final int BINS = FFT_SIZE / 2 + 1;
    private static final int SPEC = AudioState.SPECTRUM_BANDS;
    private static final int WAVE = AudioState.WAVE_SIZE;
    private static final double LN4 = Math.log(4.0);
    /** Seconds of continuous quiet input before {@code silent} is reported. */
    private static final double SILENCE_GATE = 0.25;

    private final Fft fft = new Fft(FFT_SIZE);
    private final float[] re = new float[FFT_SIZE];
    private final float[] im = new float[FFT_SIZE];
    private final float[] mag = new float[BINS];
    private final float[] logMag = new float[BINS];
    private final float[] prevLogMag = new float[BINS];
    private boolean havePrev;

    private float sampleRate;
    private boolean windowed;
    private float binHz;
    private int bassLo, bassHi, kickLo, kickHi, midLo, midHi;
    private int snLo1, snHi1, snLo2, snHi2, highLo, highHi, hatLo, hatHi, maxBin;
    private final int[] specLo = new int[SPEC];
    private final int[] specHi = new int[SPEC];

    // Adaptive gain (peak envelopes falling over ~10 s).
    private float envBass, envMid, envHigh, waveEnv;
    private final float[] envSpec = new float[SPEC];
    private final float[] specRaw = new float[SPEC];
    private final float[] decimated = new float[256];

    // Refractory times and the minimum band level (relative to its 10 s peak) for an onset.
    private final OnsetBand kick = new OnsetBand(0.100, 0.3f);
    private final OnsetBand snare = new OnsetBand(0.080, 0.15f);
    private final OnsetBand hat = new OnsetBand(0.050, 0.1f);
    private final TempoEstimator tempo = new TempoEstimator();
    private final OnsetTempo onsetTempo = new OnsetTempo();

    // Band balance, brightness and volume (from the raw spectrum / level, before the adaptive gain).
    private static final float BAL_BASS_HZ = 180f, BAL_HIGH_HZ = 2000f;
    private final float[] toneBand = new float[SPEC];
    private float grpBass, grpMid, grpHigh;
    private boolean haveTone;
    private float noiseFloorDb = -60f, volumeDb = LEVEL_MIN;
    /** dB of the automatic gain applied before the analyser (0: none); subtracted for the pre-gain volume. */
    private float inputGainDb;
    // Room noise floor: the quietest 2 s level of the last minute (one sample a second), learnt only after the input
    // has settled (the first frames after the mic opens are near-silent and used to pin it at -80 dB, so a fridge or a
    // fan read as loud music), and never raised while music plays (a song's quiet parts are not the room).
    private final float[] lvlRing = new float[60];
    private int lvlN, lvlI;
    private double lvlNext, inputFor, musicQuietFor = 1e9, settleNext;
    private float settlePrev = -200f;
    private boolean levelSeeded, floorSeeded;
    static final double SETTLE = 0.5, FLOOR_START = 2.5, FLOOR_HOLD = 10.0;
    static final float FLOOR_RISE = 0.2f;   // dB per second, at most
    // All levels below are pre-gain dBFS (the input's own level, the automatic gain taken out). Measured on a TV's
    // built-in mic: a quiet room -86..-90 dBFS, music at a normal level -68..-73 dBFS, i.e. only ~13..22 dB apart.
    // Phone mics read both higher; TV playback capture gives music near -20 dBFS and digital silence otherwise.
    /**
     * The room is assumed at most this loud when the floor is first learnt (the app may open while music plays): just
     * over the TV's quiet room, so music heard from the start still reads >= ~14 dB over it; a louder (phone) room is
     * learnt upwards once quiet (FLOOR_HOLD / FLOOR_STALE).
     */
    static final float FLOOR_SEED_MAX = -84f;
    /**
     * Floor range. Low end: under the TV mic's quiet room (and 16-bit near-silence). High end: a room louder than
     * -35 dBFS is not taken as the floor, so anything at least that loud still reads as music after a long stretch
     * (TV playback: continuous music at about -20 dBFS lets the stale floor rise up to here, never onto the music).
     */
    static final float FLOOR_MIN = -100f, FLOOR_MAX = -35f;
    /** Lowest level tracked (digital silence reads as this). */
    static final float LEVEL_MIN = -100f;
    /**
     * Volume mapping: 0 up to VOL_ZERO dB over the floor (a quiet room's level wobbles a few dB around its own floor),
     * 1 at VOL_ZERO + VOL_SPAN. The TV mic's music (13..22 dB over the room) reads 0.35..0.8; the music gate's
     * thresholds (MusicPresence.Gate: wake 0.2, keep 0.1) sit at 10 and 8 dB over the room.
     */
    static final float VOL_ZERO = 6f, VOL_SPAN = 20f;
    /**
     * Distinct rhythm hits within {@link #MUSIC_WINDOW} s that hold the floor still: music at 80 bpm or more has them
     * on the beats alone; a noisy room's stray thumps and noise onsets (a few per 10 s) do not, so the floor learns it.
     */
    static final int MUSIC_HITS = 4;
    static final double MUSIC_WINDOW = 3.0;
    /** A floor this far under the quietest 2 s of the last minute is stale (learnt too early): it rises anyway. */
    static final float FLOOR_STALE = 25f;
    private int balBassEnd, balMidEnd;   // band index ranges [0, balBassEnd), [balBassEnd, balMidEnd), [balMidEnd, SPEC)
    private final double[] hitTimes = new double[16];
    private int hitHead;
    private final double[] busyTimes = new double[64];
    private int busyHead;

    // Tempo / phase-locked loop.
    private double lastTempoEval = Double.NEGATIVE_INFINITY;
    private double activeTime;
    private boolean bpmKnown;
    private boolean locked;
    private float candidateBpm;
    private int candidateCount;
    private int missCount;
    private double phaseCorrection;

    // Breakdown / drop.
    private boolean haveLong;
    private double shortE, longE, longTime, highShort;
    private boolean inBreakdown;
    private double breakdownLong, breakdownAvg, highMin, breakdownStart;
    private double pendingDrop = Double.NaN;
    private double pendingBase;

    // Music clock.
    private float runMean;
    private boolean haveRunMean;
    private float eSmooth = 1f;

    private final AudioState cur = new AudioState();

    AudioAnalyzer() {
        Arrays.fill(busyTimes, Double.NEGATIVE_INFINITY);
        Arrays.fill(hitTimes, Double.NEGATIVE_INFINITY);
    }

    /** The linear gain applied to the input before {@link #process} (1: none). */
    void setInputGain(float gain) {
        inputGainDb = gain > 0f && !Float.isInfinite(gain) ? (float) (20.0 * Math.log10(gain)) : 0f;
    }

    AudioState state() {
        return cur;
    }

    void configure(float rate, boolean windowedInput) {
        if (rate == sampleRate && windowedInput == windowed) {
            return;
        }
        sampleRate = rate;
        windowed = windowedInput;
        binHz = rate / FFT_SIZE;
        int nyquistBin = BINS - 1;
        bassLo = lo(30);
        bassHi = hi(150, bassLo);
        kickLo = lo(40);
        kickHi = hi(120, kickLo);
        midLo = lo(150);
        midHi = hi(2000, midLo);
        snLo1 = lo(150);
        snHi1 = hi(250, snLo1);
        snLo2 = lo(1000);
        snHi2 = hi(4000, snLo2);
        highLo = lo(4000);
        highHi = hi(12000, highLo);
        hatLo = lo(windowedInput ? 5000 : 6000);
        hatHi = hi(16000, hatLo);
        double ratio = 16000.0 / 40.0;
        for (int i = 0; i < SPEC; i++) {
            double f1 = 40.0 * Math.pow(ratio, i / (double) SPEC);
            double f2 = 40.0 * Math.pow(ratio, (i + 1) / (double) SPEC);
            int l = lo((float) f1);
            int h = (int) Math.floor(f2 / binHz);
            if (h < l) {
                l = Math.max(1, Math.min(nyquistBin, (int) Math.round(Math.sqrt(f1 * f2) / binHz)));
                h = l;
            }
            specLo[i] = l;
            specHi[i] = Math.min(h, nyquistBin);
        }
        maxBin = Math.max(hatHi, Math.max(highHi, specHi[SPEC - 1]));
        balBassEnd = 0;
        balMidEnd = 0;
        for (int i = 0; i < SPEC; i++) {
            double fc = 40.0 * Math.pow(ratio, (i + 0.5) / SPEC);
            if (fc < BAL_BASS_HZ) balBassEnd = i + 1;
            if (fc < BAL_HIGH_HZ) balMidEnd = i + 1;
        }
        havePrev = false;
    }

    private int lo(float f) {
        return Math.max(1, Math.min(BINS - 1, (int) Math.ceil(f / binHz)));
    }

    private int hi(float f, int lo) {
        int h = Math.min(BINS - 1, (int) Math.floor(f / binHz));
        return Math.max(h, lo);
    }

    /**
     * Analyses one frame. {@code t} is the frame time (monotonic seconds), {@code dt} the time
     * since the previous frame and {@code latency} the estimated delay from an onset to its
     * detection in this frame.
     */
    void process(float[] frame, int len, float[] window, float windowSum, double t, double dt,
            double latency) {
        AudioState s = cur;

        double sq = 0.0;
        boolean zero = true;
        for (int i = 0; i < len; i++) {
            float x = frame[i];
            sq += x * x;
            if (x != 0f) {
                zero = false;
            }
        }
        float rms = (float) Math.sqrt(sq / len);
        boolean silentFrame = zero || rms < (windowed ? 0.006f : 0.0004f);

        // Spectrum.
        for (int i = 0; i < FFT_SIZE; i++) {
            re[i] = i < len ? frame[i] * window[i] : 0f;
            im[i] = 0f;
        }
        fft.transform(re, im);
        float scale = 2f / windowSum;
        for (int k = 0; k < BINS; k++) {
            mag[k] = scale * (float) Math.sqrt(re[k] * re[k] + im[k] * im[k]);
        }
        float bassRaw = bandAmp(bassLo, bassHi);
        float midRaw = bandAmp(midLo, midHi);
        float highRaw = bandAmp(highLo, highHi);

        // Spectral flux on log magnitudes (gain invariant above the noise floor).
        float eps = windowed ? 1e-3f : 3e-5f;
        for (int k = 0; k <= maxBin; k++) {
            logMag[k] = (float) Math.log(mag[k] + eps);
        }
        float fluxKick = 0f, fluxSnare = 0f, fluxHat = 0f;
        if (havePrev) {
            fluxKick = flux(kickLo, kickHi, 0, -1);
            fluxSnare = flux(snLo1, snHi1, snLo2, snHi2);
            fluxHat = flux(hatLo, hatHi, 0, -1);
        }
        System.arraycopy(logMag, 0, prevLogMag, 0, maxBin + 1);
        havePrev = true;

        // Silence gate.
        if (silentFrame) {
            s.silentFor += dt;
        } else {
            s.silentFor = 0.0;
        }
        boolean silent = s.silentFor > SILENCE_GATE;
        s.silent = silent;
        float release = (float) (1.0 - Math.exp(-dt / (silent ? 0.2 : 0.12)));

        // Adaptive gain and band levels.
        float decay = (float) Math.exp(-dt / 10.0);
        float floor = windowed ? 0.01f : 0.002f;
        if (!silentFrame) {
            envBass = Math.max(Math.max(bassRaw, envBass * decay), floor);
            envMid = Math.max(Math.max(midRaw, envMid * decay), floor);
            envHigh = Math.max(Math.max(highRaw, envHigh * decay), floor);
        }
        s.bass = follow(s.bass, silentFrame ? 0f : level(bassRaw, envBass, 1.15f, 1.2f), release);
        s.mid = follow(s.mid, silentFrame ? 0f : level(midRaw, envMid, 1.15f, 1.2f), release);
        s.high = follow(s.high, silentFrame ? 0f : level(highRaw, envHigh, 1.15f, 1.2f), release);

        float envMax = 0f;
        for (int i = 0; i < SPEC; i++) {
            float v = bandAmp(specLo[i], specHi[i]);
            if (!silentFrame) {
                envSpec[i] = Math.max(Math.max(v, envSpec[i] * decay), floor * 0.25f);
            }
            envMax = Math.max(envMax, envSpec[i]);
            specRaw[i] = v;
        }
        for (int i = 0; i < SPEC; i++) {
            float denom = Math.max(envSpec[i], 0.1f * envMax);
            float target = silentFrame ? 0f : level(specRaw[i], denom, 1.25f, 1.3f);
            s.spectrum[i] = follow(s.spectrum[i], target, release);
        }

        updateTone(rms, silentFrame, t, dt);

        // Onsets.
        boolean allow = !silentFrame && !silent;
        double te = t - latency;
        float onsetFloor = 0.05f;
        float snareLow = bandAmp(snLo1, snHi1);
        float snareHigh = bandAmp(snLo2, snHi2);
        float snareAmp = (float) Math.sqrt(snareLow * snareLow + snareHigh * snareHigh);
        // A 1024-sample window holds ~1 cycle of a bass note, so its level wobbles with phase;
        // windowed kicks must also raise the band level clearly over the previous window.
        kick.riseRatio = windowed ? 1.4f : 0f;
        boolean isKick = kick.update(fluxKick, bandAmp(kickLo, kickHi), te, dt, allow, onsetFloor);
        boolean isSnare = snare.update(fluxSnare, snareAmp, te, dt, allow, onsetFloor);
        boolean isHat = hat.update(fluxHat, bandAmp(hatLo, hatHi), te, dt, allow, onsetFloor);
        double previousKick = s.tKick;
        if (isKick) {
            s.tKick = kick.eventTime;
            onsetTempo.add(kick.eventTime);
            pushHit(kick.eventTime);
        }
        if (isSnare) {
            s.tSnare = snare.eventTime;
            pushBusy(snare.eventTime);
            onsetTempo.add(snare.eventTime);
            pushHit(snare.eventTime);
        }
        if (isHat) {
            s.tHat = hat.eventTime;
            pushBusy(hat.eventTime);
            onsetTempo.add(hat.eventTime);
            pushHit(hat.eventTime);
        }

        onsetTempo.update(t);
        s.tempo = onsetTempo.bpm;
        s.tempoConf = onsetTempo.confidence;

        // Tempo.
        float strength = allow
                ? kick.strength + 0.6f * snare.strength + 0.3f * hat.strength
                : 0f;
        tempo.add(te, strength);
        if (!silentFrame) {
            activeTime += dt;
        }
        // Tempo is held through breakdowns, where sparse onsets give unreliable periodicity.
        if (!silent && !inBreakdown && activeTime >= 3.0 && t - lastTempoEval >= 0.25) {
            lastTempoEval = t;
            updateBpm(tempo.estimate(windowed ? 1200 : 800));
        }

        // Beat: free-running clock with phase-locked corrections; never goes backwards.
        double bpm = s.bpm;
        if (s.silentFor < 8.0) {
            double step = dt * bpm / 60.0;
            double c = clamp(phaseCorrection, -0.5 * step, 0.5 * step);
            phaseCorrection -= c;
            s.beat += step + c;
        }
        double beatSeconds = 60.0 / bpm;
        boolean snareLeads = isSnare
                && (Double.isNaN(previousKick) || te - previousKick > 4.0 * beatSeconds);
        if (bpmKnown && (isKick || snareLeads)) {
            lockPhase(t, isKick ? kick.eventTime : snare.eventTime);
        }

        // Breakdown, riser and drop.
        float riserTarget = 0f;
        if (!silent) {
            double eRaw = bassRaw + midRaw;
            double aShort = 1.0 - Math.exp(-dt / 0.5);
            if (!haveLong) {
                haveLong = true;
                shortE = eRaw;
                longE = eRaw;
                highShort = highRaw;
                longTime = 0.0;
            }
            shortE += (eRaw - shortE) * aShort;
            highShort += (highRaw - highShort) * aShort;
            if (!inBreakdown) {
                longE += (eRaw - longE) * (1.0 - Math.exp(-dt / 8.0));
                longTime += dt;
            }
            double barSeconds = 4.0 * beatSeconds;
            double sinceKick = Double.isNaN(s.tKick) ? Double.POSITIVE_INFINITY : t - s.tKick;
            if (!inBreakdown) {
                if (longTime > 4.0 && shortE < 0.55 * longE && sinceKick > 2.0 * barSeconds) {
                    inBreakdown = true;
                    breakdownLong = longE;
                    breakdownAvg = shortE;
                    highMin = highShort;
                    breakdownStart = t;
                    pendingDrop = Double.NaN;
                }
            } else {
                highMin = Math.min(highMin, highShort);
                if (Double.isNaN(pendingDrop)) {
                    breakdownAvg += (shortE - breakdownAvg) * (1.0 - Math.exp(-dt / 2.0));
                    if (isKick) {
                        pendingDrop = kick.eventTime;
                        pendingBase = Math.max(breakdownAvg, 1e-9);
                    }
                }
                if (!Double.isNaN(pendingDrop)) {
                    if (shortE > Math.max(1.6 * pendingBase, 0.5 * breakdownLong)) {
                        s.drop = pendingDrop;
                        reanchor(s.beat - (t - pendingDrop) / beatSeconds);
                        inBreakdown = false;
                        pendingDrop = Double.NaN;
                    } else if (t - pendingDrop > 0.75) {
                        pendingDrop = Double.NaN;
                    }
                }
                if (inBreakdown && t - breakdownStart > 90.0) {
                    inBreakdown = false;
                }
            }
            if (inBreakdown) {
                double ratio = highShort / Math.max(highMin, 1e-9);
                riserTarget = (float) clamp(Math.log(Math.max(ratio, 1e-9)) / LN4, 0.0, 1.0);
            }
        } else if (s.silentFor > 2.0) {
            inBreakdown = false;
            pendingDrop = Double.NaN;
        }
        s.riser += (riserTarget - s.riser) * (float) (1.0 - Math.exp(-dt / 0.3));

        // Busy, energy, averages.
        int recent = 0;
        for (double bt : busyTimes) {
            if (t - bt <= 2.0) {
                recent++;
            }
        }
        float busyTarget = silent ? 0f : Math.min(1f, recent / 16f);
        s.busy += (busyTarget - s.busy) * (float) (1.0 - Math.exp(-dt / 0.3));
        s.busyInt += s.busy * (float) dt;
        float energyTarget = silent ? 0f : Math.min(1f, (s.bass + s.mid + s.high) / 3f);
        float aHalf = (float) (1.0 - Math.exp(-dt / (silent ? 0.2 : 0.5)));
        s.energy += (energyTarget - s.energy) * aHalf;
        s.bass05 += (s.bass - s.bass05) * aHalf;
        s.high05 += (s.high - s.high05) * aHalf;

        // Music clock.
        float bm = 0.5f * (s.bass + s.mid);
        if (!silent) {
            if (!haveRunMean) {
                runMean = bm;
                haveRunMean = true;
            } else {
                runMean += (bm - runMean) * (float) (1.0 - Math.exp(-dt / 10.0));
            }
            float eInst = bm / Math.max(runMean, 0.05f);
            eSmooth += (eInst - eSmooth) * (float) (1.0 - Math.exp(-dt / 0.5));
            eSmooth = Math.max(0f, Math.min(2f, eSmooth));
            s.mcRate = 0.6f + 0.8f * Math.min(eSmooth, 1.5f);
        } else {
            s.mcRate = 0.6f;
        }
        s.musicClock += dt * s.mcRate;

        updateWave(frame, len, dt, silent, release);

        s.time = t;
        s.valid = true;
    }

    /**
     * Band balance and brightness from the raw band amplitudes (specRaw: equal log-width bands, so pink noise gives
     * equal values), and the pre-gain volume from the frame RMS over a tracked room noise floor.
     */
    private void updateTone(float rms, boolean silentFrame, double t, double dt) {
        AudioState s = cur;
        if (!silentFrame) {
            float b = 0f, m = 0f, h = 0f;
            for (int i = 0; i < SPEC; i++) {
                if (i < balBassEnd) b += specRaw[i];
                else if (i < balMidEnd) m += specRaw[i];
                else h += specRaw[i];
            }
            b /= Math.max(1, balBassEnd);
            m /= Math.max(1, balMidEnd - balBassEnd);
            h /= Math.max(1, SPEC - balMidEnd);
            float a3 = (float) (1.0 - Math.exp(-dt / 3.0)), a2 = (float) (1.0 - Math.exp(-dt / 2.0));
            if (!haveTone) {
                haveTone = true;
                grpBass = b;
                grpMid = m;
                grpHigh = h;
                System.arraycopy(specRaw, 0, toneBand, 0, SPEC);
            } else {
                grpBass += (b - grpBass) * a3;
                grpMid += (m - grpMid) * a3;
                grpHigh += (h - grpHigh) * a3;
                for (int i = 0; i < SPEC; i++) toneBand[i] += (specRaw[i] - toneBand[i]) * a2;
            }
            float sum = grpBass + grpMid + grpHigh;
            if (sum > 1e-9f) {
                s.balBass = grpBass / sum;
                s.balMid = grpMid / sum;
                s.balHigh = grpHigh / sum;
            }
            double wsum = 0, isum = 0;
            for (int i = 0; i < SPEC; i++) {
                wsum += toneBand[i];
                isum += i * toneBand[i];
            }
            if (wsum > 1e-9) s.brightness = (float) (isum / wsum / (SPEC - 1));
        }
        // volume: the 2 s pre-gain level in dB over the room's noise floor; 0 at floor + VOL_ZERO, 1 at + VOL_SPAN more
        float db = rms > 1e-7f ? (float) (20.0 * Math.log10(rms)) - inputGainDb : -140f;
        if (rms > 1e-7f) inputFor += dt;
        if (!levelSeeded && inputFor > SETTLE) {
            levelSeeded = true;
            volumeDb = db;
        }
        volumeDb += (Math.max(db, LEVEL_MIN) - volumeDb) * (float) (1.0 - Math.exp(-dt / 2.0));
        // some mics fade in over several seconds: learn the floor once the 2 s level holds within 2 dB for a second
        boolean settled = floorSeeded;
        if (!floorSeeded && inputFor > FLOOR_START) {
            settleNext -= dt;
            if (settleNext <= 0) {
                settleNext = 1.0;
                settled = Math.abs(volumeDb - settlePrev) < 2f;
                settlePrev = volumeDb;
            }
        }
        if (settled) {
            if (!floorSeeded) {
                floorSeeded = true;
                // the room is assumed at most FLOOR_SEED_MAX (it may start with music playing); it learns the rest
                noiseFloorDb = Math.min(volumeDb, FLOOR_SEED_MAX);
                lvlNext = 0;
            }
            lvlNext -= dt;
            if (lvlNext <= 0) {
                lvlNext = 1.0;
                lvlRing[lvlI] = volumeDb;
                lvlI = (lvlI + 1) % lvlRing.length;
                if (lvlN < lvlRing.length) lvlN++;
            }
            float mn = volumeDb;
            for (int i = 0; i < lvlN; i++) mn = Math.min(mn, lvlRing[i]);
            // music: clearly over the floor with several rhythm hits in the last 3 s (the floor holds still then); a
            // noisy room's stray onsets now and then do not hold it, so the floor learns that room
            boolean music = s.volume >= 0.1f && recentHits(t) >= MUSIC_HITS;
            musicQuietFor = music ? 0 : musicQuietFor + dt;
            if (mn < noiseFloorDb) {
                noiseFloorDb += (mn - noiseFloorDb) * (float) (1.0 - Math.exp(-dt / 0.5));
            } else if (musicQuietFor > FLOOR_HOLD || mn - noiseFloorDb > FLOOR_STALE) {
                noiseFloorDb = Math.min(mn, noiseFloorDb + FLOOR_RISE * (float) dt);
            }
            noiseFloorDb = Math.max(FLOOR_MIN, Math.min(FLOOR_MAX, noiseFloorDb));
        }
        s.volume = floorSeeded ? (float) clamp((volumeDb - noiseFloorDb - VOL_ZERO) / VOL_SPAN, 0.0, 1.0) : 0f;
    }

    /** Notes a rhythm onset; the kick, snare and hat onsets of one hit (within 150 ms) count once. */
    private void pushHit(double time) {
        double previous = hitTimes[(hitHead + hitTimes.length - 1) % hitTimes.length];
        if (Math.abs(time - previous) < 0.15) return;
        hitTimes[hitHead] = time;
        hitHead = (hitHead + 1) % hitTimes.length;
    }

    private int recentHits(double t) {
        int c = 0;
        for (double h : hitTimes) if (t - h < MUSIC_WINDOW) c++;
        return c;
    }

    private void updateWave(float[] frame, int len, double dt, boolean silent, float release) {
        AudioState s = cur;
        if (silent) {
            for (int j = 0; j < WAVE; j++) {
                s.wave[j] -= s.wave[j] * release;
            }
            return;
        }
        int stride = Math.max(1, len / 128);
        int nd = Math.min(decimated.length, len / stride);
        for (int j = 0; j < nd; j++) {
            float acc = 0f;
            int base = j * stride;
            for (int k = 0; k < stride; k++) {
                acc += frame[base + k];
            }
            decimated[j] = acc / stride;
        }
        for (int j = nd; j < WAVE; j++) {
            decimated[j] = 0f;
        }
        int start = 0;
        for (int j = 1; j + WAVE <= nd; j++) {
            if (decimated[j - 1] < 0f && decimated[j] >= 0f) {
                start = j;
                break;
            }
        }
        float peak = 0f;
        for (int j = 0; j < WAVE; j++) {
            peak = Math.max(peak, Math.abs(decimated[start + j]));
        }
        waveEnv = Math.max(Math.max(peak, waveEnv * (float) Math.exp(-dt / 3.0)),
                windowed ? 0.02f : 0.005f);
        for (int j = 0; j < WAVE; j++) {
            s.wave[j] = Math.max(-1f, Math.min(1f, decimated[start + j] / waveEnv));
        }
    }

    private void updateBpm(float estimate) {
        if (estimate <= 0f) {
            return;
        }
        AudioState s = cur;
        if (!bpmKnown) {
            s.bpm = estimate;
            bpmKnown = true;
            locked = false;
            candidateCount = 0;
            return;
        }
        if (Math.abs(estimate - s.bpm) / s.bpm < 0.04f) {
            s.bpm += 0.25f * (estimate - s.bpm);
            candidateCount = 0;
        } else if (candidateCount > 0
                && Math.abs(estimate - candidateBpm) / candidateBpm < 0.03f) {
            if (++candidateCount >= 8) {
                s.bpm = estimate;
                locked = false;
                candidateCount = 0;
            }
        } else {
            candidateBpm = estimate;
            candidateCount = 1;
        }
    }

    private void lockPhase(double t, double onsetTime) {
        AudioState s = cur;
        double pos = s.beat - (t - onsetTime) * s.bpm / 60.0;
        double e = Math.rint(pos) - pos;
        if (!locked) {
            // Initial lock: only ever jump forward.
            s.beat += e >= 0.0 ? e : 1.0 + e;
            phaseCorrection = 0.0;
            locked = true;
            missCount = 0;
        } else if (Math.abs(e) < 0.3) {
            phaseCorrection = clamp(phaseCorrection + 0.2 * e, -0.5, 0.5);
            missCount = 0;
        } else if (++missCount > 8) {
            locked = false;
        }
    }

    /** Starts a new bar and phrase at the beat nearest to {@code beatAtDrop}. */
    private void reanchor(double beatAtDrop) {
        AudioState s = cur;
        long k = Math.round(beatAtDrop);
        long rel = k - s.anchorBeat;
        int barAtK = s.barBase + (int) floorDiv(rel, 4);
        int phraseAtK = s.phraseBase + (int) floorDiv(rel, 64);
        s.barBase = floorMod(rel, 4) == 0 ? barAtK : barAtK + 1;
        s.phraseBase = floorMod(rel, 64) == 0 ? phraseAtK : phraseAtK + 1;
        s.anchorBeat = k;
    }

    private void pushBusy(double t) {
        busyTimes[busyHead] = t;
        busyHead = (busyHead + 1) % busyTimes.length;
    }

    private float bandAmp(int lo, int hi) {
        double sum = 0.0;
        for (int k = lo; k <= hi; k++) {
            sum += mag[k] * mag[k];
        }
        return (float) Math.sqrt(sum);
    }

    private float flux(int lo1, int hi1, int lo2, int hi2) {
        float sum = 0f;
        int count = 0;
        for (int k = lo1; k <= hi1; k++) {
            float d = logMag[k] - prevLogMag[k];
            if (d > 0f) {
                sum += d;
            }
            count++;
        }
        for (int k = lo2; k <= hi2; k++) {
            float d = logMag[k] - prevLogMag[k];
            if (d > 0f) {
                sum += d;
            }
            count++;
        }
        return count > 0 ? sum / count : 0f;
    }

    private static float level(float raw, float env, float gain, float max) {
        return Math.min(max, gain * raw / Math.max(env, 1e-9f));
    }

    private static float follow(float current, float target, float release) {
        return target > current ? target : current + (target - current) * release;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static long floorDiv(long a, long b) {
        long q = a / b;
        if ((a % b != 0) && ((a < 0) != (b < 0))) {
            q--;
        }
        return q;
    }

    private static long floorMod(long a, long b) {
        return a - floorDiv(a, b) * b;
    }

    /** Per-band onset picker: adaptive median + k*MAD threshold over ~0.5 s, refractory time. */
    static final class OnsetBand {
        private static final int HISTORY = 96;
        private final double refractory;
        private final float presence;
        private float ampPeak;
        private float previousAmp;
        private double armed = Double.NaN;
        /** Time of the onset reported by the last {@code update} that returned true. */
        double eventTime;
        /** When > 0, the band level must exceed the previous frame's by this factor. */
        float riseRatio;
        private final float[] history = new float[HISTORY];
        private final double[] historyTime = new double[HISTORY];
        private final float[] scratch = new float[HISTORY];
        private int count;
        private int head;
        private float peak;
        private double last = Double.NaN;
        /** Normalised positive deviation of the latest flux from the median (tempo input). */
        float strength;

        OnsetBand(double refractory, float presence) {
            this.refractory = refractory;
            this.presence = presence;
        }

        boolean update(float flux, float amp, double t, double dt, boolean allow,
                float absFloor) {
            if (allow) {
                ampPeak = Math.max(amp, ampPeak * (float) Math.exp(-dt / 10.0));
            }
            int m = 0;
            for (int i = 0; i < count; i++) {
                int idx = (head - 1 - i + HISTORY) % HISTORY;
                if (t - historyTime[idx] > 0.5) {
                    break;
                }
                scratch[m++] = history[idx];
            }
            float median = 0f;
            float mad = 0f;
            if (m > 0) {
                median = median(m);
                for (int i = 0; i < m; i++) {
                    scratch[i] = Math.abs(scratch[i] - median);
                }
                mad = median(m);
            }
            peak = Math.max(flux, peak * (float) Math.exp(-dt / 8.0));
            history[head] = flux;
            historyTime[head] = t;
            head = (head + 1) % HISTORY;
            count = Math.min(count + 1, HISTORY);

            float threshold = median + 3f * mad + Math.max(absFloor, 0.15f * peak);
            strength = allow ? Math.max(0f, flux - median) / Math.max(peak, absFloor) : 0f;
            boolean rising = riseRatio <= 0f || amp > riseRatio * previousAmp;
            previousAmp = amp;
            if (!allow) {
                armed = Double.NaN;
                return false;
            }
            // A transient often shows in the flux one frame before the band level builds up:
            // arm on the flux, fire once the level is present (within 60 ms).
            if (!Double.isNaN(armed) && t - armed > 0.06) {
                armed = Double.NaN;
            }
            if (Double.isNaN(armed) && m >= 3 && flux > threshold && rising
                    && (Double.isNaN(last) || t - last >= refractory)) {
                armed = t;
            }
            if (!Double.isNaN(armed) && amp >= presence * ampPeak) {
                eventTime = armed;
                last = armed;
                armed = Double.NaN;
                return true;
            }
            return false;
        }

        private float median(int m) {
            Arrays.sort(scratch, 0, m);
            return (m & 1) == 1 ? scratch[m / 2] : 0.5f * (scratch[m / 2 - 1] + scratch[m / 2]);
        }
    }

    /** Onset-strength envelope on a 10 ms grid with autocorrelation tempo estimation. */
    static final class TempoEstimator {
        private static final int CELLS = 1200; // 12 s at 100 Hz
        private static final double RATE = 100.0;
        private static final int MIN_LAG = 38; // 157.9 BPM
        private static final int MAX_LAG = 75; // 80 BPM
        private final float[] grid = new float[CELLS];
        private final float[] linear = new float[CELLS];
        private final float[] ac = new float[2 * MAX_LAG + 2];
        private final float[] score = new float[MAX_LAG + 2];
        private long lastCell = Long.MIN_VALUE;
        private int filled;

        void add(double t, float value) {
            long c = (long) Math.floor(t * RATE);
            if (lastCell == Long.MIN_VALUE) {
                lastCell = c;
                filled = 1;
            } else if (c > lastCell) {
                long gap = c - lastCell;
                if (gap >= CELLS) {
                    Arrays.fill(grid, 0f);
                } else {
                    for (long i = lastCell + 1; i <= c; i++) {
                        grid[index(i)] = 0f;
                    }
                }
                filled = (int) Math.min(CELLS, filled + gap);
                lastCell = c;
            } else if (lastCell - c >= CELLS) {
                return;
            }
            int ix = index(c);
            if (value > grid[ix]) {
                grid[ix] = value;
            }
        }

        /** Returns the tempo in BPM (80..160), or 0 when there is no confident periodicity. */
        float estimate(int cells) {
            int n = Math.min(cells, filled);
            if (n < 300) {
                return 0f;
            }
            double mean = 0.0;
            for (int i = 0; i < n; i++) {
                float v = grid[index(lastCell - n + 1 + i)];
                linear[i] = v;
                mean += v;
            }
            mean /= n;
            for (int i = 0; i < n; i++) {
                linear[i] -= (float) mean;
            }
            for (int lag = 0; lag < ac.length; lag++) {
                double sum = 0.0;
                for (int i = 0; i + lag < n; i++) {
                    sum += linear[i] * linear[i + lag];
                }
                ac[lag] = (float) (sum / (n - lag));
            }
            if (ac[0] <= 1e-9f) {
                return 0f;
            }
            int best = -1;
            float bestScore = 0f;
            for (int lag = MIN_LAG - 1; lag <= MAX_LAG + 1; lag++) {
                float sc = ac[lag] + 0.5f * (ac[lag - 1] + ac[lag + 1]);
                int l2 = 2 * lag;
                if (l2 + 1 < ac.length) {
                    sc += 0.5f * Math.max(ac[l2], Math.max(ac[l2 - 1], ac[l2 + 1]));
                }
                double octaves = Math.log((RATE * 60.0 / lag) / 120.0) / Math.log(2.0);
                sc *= (float) Math.exp(-0.5 * (octaves / 0.6) * (octaves / 0.6));
                score[lag - (MIN_LAG - 1)] = sc;
                if (lag >= MIN_LAG && lag <= MAX_LAG && sc > bestScore) {
                    bestScore = sc;
                    best = lag;
                }
            }
            if (best < 0 || bestScore < 0.2f * ac[0]) {
                return 0f;
            }
            int bi = best - (MIN_LAG - 1);
            float y0 = score[bi - 1];
            float y1 = score[bi];
            float y2 = score[bi + 1];
            float denom = y0 - 2f * y1 + y2;
            double delta = denom < 0f ? clamp(0.5 * (y0 - y2) / denom, -0.5, 0.5) : 0.0;
            return (float) (RATE * 60.0 / (best + delta));
        }

        private static int index(long c) {
            int r = (int) (c % CELLS);
            return r < 0 ? r + CELLS : r;
        }
    }
}
