package nl.neerdael.projectm.core.audio;

/**
 * Turns live audio into {@link AudioFeatures} for the built-in visualizer modes.
 *
 * Two input paths share one analyzer:
 * <ul>
 * <li>{@link #addPcm16} ("streaming"): continuous PCM is collected in a ring buffer and analysed
 * with a 2048-point FFT every 512 samples.</li>
 * <li>{@link #addPcm8} ("windowed"): each unsigned 8-bit {@code Visualizer} waveform window
 * (gapped, ~20 Hz) is analysed on its own, zero-padded to 2048 points; exact duplicates of the
 * previous window are dropped.</li>
 * </ul>
 * The audio thread performs no allocations; it copies its results into a preallocated state
 * under a short lock. {@link #latest()} (GL thread) copies that state, extrapolates the beat and
 * clocks to the current time and returns a fresh immutable snapshot.
 */
public final class AudioFeatureTap {
    /** Time source; package-private so tests can drive the analysis faster than real time. */
    interface Clock {
        double now();
    }

    private static final Clock SYSTEM_CLOCK = new Clock() {
        @Override
        public double now() {
            return AudioFeatureTap.now();
        }
    };

    private static final int FFT_SIZE = AudioAnalyzer.FFT_SIZE;
    private static final int HOP = 512;
    /** Snapshots older than this are treated as silence (input stopped). */
    private static final double STALE_SECONDS = 0.5;

    private final Clock clock;
    private final Object analysisLock = new Object();
    private final Object publishLock = new Object();
    private final Object readLock = new Object();
    private final AudioAnalyzer analyzer = new AudioAnalyzer();
    private final AudioState published = new AudioState();
    private final AudioState reading = new AudioState();
    private final float[] frame = new float[FFT_SIZE];

    // Streaming path.
    private final float[] ring = new float[FFT_SIZE];
    private final float[] streamWindow = hann(FFT_SIZE);
    private final float streamWindowSum = sum(streamWindow);
    private int ringPos;
    private int ringFill;
    private int sinceHop;
    private int streamRate;

    // Windowed path.
    private final byte[] previousWindow = new byte[FFT_SIZE];
    private int previousWindowLength = -1;
    private float[] windowedWindow = hann(1024);
    private float windowedWindowSum = sum(windowedWindow);
    private double lastWindowTime = Double.NaN;

    // Reader-side monotonic guards (GL thread).
    private double lastBeatOut = Double.NEGATIVE_INFINITY;
    private double lastClockOut = Double.NEGATIVE_INFINITY;
    // Reader-side offsets added to the analyser's beat and music clock after a pause (see latest()).
    private double beatOffset;
    private double clockOffset;
    private double lastRead = Double.NaN;
    private boolean wasStale;

    public AudioFeatureTap() {
        this(SYSTEM_CLOCK);
    }

    AudioFeatureTap(Clock clock) {
        this.clock = clock;
    }

    /** Monotonic seconds; the clock used for every time in {@link AudioFeatures}. */
    public static double now() {
        return System.nanoTime() * 1e-9;
    }

    /** Adds signed 16-bit mono PCM (microphone or playback capture). Called on the audio thread. */
    public void addPcm16(short[] pcm, int count, int sampleRateHz) {
        addPcm16(pcm, count, sampleRateHz, 1f);
    }

    /**
     * Adds signed 16-bit mono PCM that an automatic gain already raised by {@code gain} (linear,
     * this block's). The band levels and onsets use the gained signal; the volume is measured
     * before the gain (the frame level minus 20·log10(gain)), so it reflects how loud the room is.
     */
    public void addPcm16(short[] pcm, int count, int sampleRateHz, float gain) {
        if (pcm == null || sampleRateHz <= 0) {
            return;
        }
        int n = Math.min(count, pcm.length);
        if (n <= 0) {
            return;
        }
        synchronized (analysisLock) {
            double tNow = clock.now();
            if (sampleRateHz != streamRate) {
                streamRate = sampleRateHz;
                ringPos = 0;
                ringFill = 0;
                sinceHop = 0;
            }
            analyzer.configure(sampleRateHz, false);
            analyzer.setInputGain(gain);
            double hopSeconds = HOP / (double) sampleRateHz;
            boolean analysed = false;
            for (int i = 0; i < n; i++) {
                ring[ringPos] = pcm[i] * (1f / 32768f);
                ringPos = (ringPos + 1) & (FFT_SIZE - 1);
                if (ringFill < FFT_SIZE) {
                    ringFill++;
                }
                if (++sinceHop >= HOP && ringFill >= FFT_SIZE) {
                    sinceHop = 0;
                    for (int j = 0; j < FFT_SIZE; j++) {
                        frame[j] = ring[(ringPos + j) & (FFT_SIZE - 1)];
                    }
                    double t = tNow - (n - 1 - i) / (double) sampleRateHz;
                    analyzer.process(frame, FFT_SIZE, streamWindow, streamWindowSum, t, hopSeconds,
                            hopSeconds);
                    analysed = true;
                }
            }
            if (analysed) {
                publish();
            }
        }
    }

    /**
     * Adds one unsigned 8-bit {@code android.media.audiofx.Visualizer} waveform window. Called on
     * the Visualizer thread; exact duplicates of the previous window are ignored.
     */
    public void addPcm8(byte[] unsigned8, int count, int samplingRateMilliHz) {
        if (unsigned8 == null || samplingRateMilliHz <= 0) {
            return;
        }
        int n = Math.min(count, unsigned8.length);
        if (n <= 0) {
            return;
        }
        int offset = 0;
        if (n > FFT_SIZE) {
            offset = n - FFT_SIZE;
            n = FFT_SIZE;
        }
        synchronized (analysisLock) {
            if (isDuplicate(unsigned8, offset, n)) {
                return;
            }
            System.arraycopy(unsigned8, offset, previousWindow, 0, n);
            previousWindowLength = n;
            float sampleRate = samplingRateMilliHz / 1000f;
            if (windowedWindow.length != n) {
                // Only when the capture size changes, never per window.
                windowedWindow = hann(n);
                windowedWindowSum = sum(windowedWindow);
            }
            for (int i = 0; i < n; i++) {
                frame[i] = ((unsigned8[offset + i] & 0xFF) - 128) * (1f / 128f);
            }
            double t = clock.now();
            double dt = Double.isNaN(lastWindowTime) ? 0.05 : t - lastWindowTime;
            dt = Math.max(0.005, Math.min(0.25, dt));
            lastWindowTime = t;
            analyzer.configure(sampleRate, true);
            analyzer.setInputGain(1f);
            analyzer.process(frame, n, windowedWindow, windowedWindowSum, t, dt,
                    0.5 * n / sampleRate);
            publish();
        }
    }

    /** Current features extrapolated to now. Never null; cheap; intended once per GL frame. */
    public AudioFeatures latest() {
        synchronized (readLock) {
            synchronized (publishLock) {
                reading.copyFrom(published);
            }
            AudioState s = reading;
            double now = clock.now();
            double gap = s.valid ? Math.max(0.0, now - s.time) : 0.0;
            boolean stale = gap > STALE_SECONDS;
            // Beat free-runs for 8 s of silence (or missing input), then holds.
            double advance = Math.min(gap, Math.max(0.0, 8.0 - s.silentFor));
            double beatRaw = s.beat + advance * s.bpm / 60.0;
            double mcRaw = s.musicClock + gap * (stale ? 0.6 : s.mcRate);
            // After a pause (no frames read for a while) or when fresh snapshots return after a stale
            // stretch, the analyser's values no longer line up with what was output (the stale
            // extrapolation ran ahead, or the analyser kept running while nothing was read):
            // continue from the last output instead of jumping ahead or freezing until the analyser
            // catches up. The beat moves by whole beats only, so its phase stays on the music.
            boolean readerGap = !Double.isNaN(lastRead) && now - lastRead > STALE_SECONDS;
            lastRead = now;
            if (lastBeatOut != Double.NEGATIVE_INFINITY && (readerGap || (wasStale && !stale))) {
                beatOffset = Math.ceil(lastBeatOut - beatRaw);
                clockOffset = lastClockOut - mcRaw;
            }
            wasStale = stale;
            double beat = Math.max(beatRaw + beatOffset, lastBeatOut);
            lastBeatOut = beat;
            double mc = Math.max(mcRaw + clockOffset, lastClockOut);
            lastClockOut = mc;
            float scale = stale ? (float) Math.exp(-(gap - STALE_SECONDS) / 0.2) : 1f;
            return new AudioFeatures(s, now, beat, mc, s.silent || stale, scale);
        }
    }

    private void publish() {
        synchronized (publishLock) {
            published.copyFrom(analyzer.state());
        }
    }

    private boolean isDuplicate(byte[] data, int offset, int n) {
        if (n != previousWindowLength) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            if (data[offset + i] != previousWindow[i]) {
                return false;
            }
        }
        return true;
    }

    private static float[] hann(int n) {
        float[] w = new float[n];
        if (n == 1) {
            w[0] = 1f;
            return w;
        }
        for (int i = 0; i < n; i++) {
            w[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / (n - 1)));
        }
        return w;
    }

    private static float sum(float[] a) {
        float s = 0f;
        for (float v : a) {
            s += v;
        }
        return Math.max(s, 1e-6f);
    }
}
