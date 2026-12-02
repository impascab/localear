package nl.neerdael.projectm.core.audio;

/**
 * Tempo (BPM) with a confidence value from the detected onset times (kick, snare, hat) of the last {@link #WINDOW}
 * seconds. Separate from the beat clock's {@link AudioAnalyzer.TempoEstimator} (which keeps 120 as a default and never
 * says "unknown"); this one reports 0 when it cannot hear a steady pulse.
 * <ul>
 *   <li>Inter-onset intervals of order 1..4 (weight 1/k) go into a histogram over log2(BPM), 30..600 BPM.</li>
 *   <li>Each candidate in 70..180 BPM scores its own bin plus half / double (weight .5) and quarter / quadruple
 *   (.25) time, with a broad prior around 110 BPM; the best candidate wins.</li>
 *   <li>Confidence = share of the consecutive intervals that are close (4.5%) to 1/4, 1/2, 1, 3/2, 2, 3 or 4 beats.</li>
 *   <li>A confident estimate (>= {@link #CONFIDENT}, twice in a row within 4%) is taken over (glided when close to the last one); otherwise the
 *   last value is held while the confidence decays over ~4 s, and below {@link #UNKNOWN} the tempo reads 0.</li>
 * </ul>
 * No allocations after construction.
 */
final class OnsetTempo {
    static final double WINDOW = 8.0;
    static final float CONFIDENT = 0.6f, UNKNOWN = 0.15f;
    private static final int RING = 96;
    private static final double MIN_BPM = 30, MAX_BPM = 600, BINS_PER_OCT = 48;
    private static final int NB = (int) (BINS_PER_OCT * Math.log(MAX_BPM / MIN_BPM) / Math.log(2)) + 1;

    private final double[] times = new double[RING];
    private final double[] work = new double[RING];
    private final double[] hist = new double[NB];
    private int head, count;
    private double lastEval = Double.NEGATIVE_INFINITY;
    private float pending;   // a confident estimate waiting for a second, agreeing one

    /** Current tempo in BPM (0 = unknown) and confidence 0..1. */
    float bpm, confidence;

    void reset() {
        head = 0;
        count = 0;
        pending = 0f;
        bpm = 0f;
        confidence = 0f;
        lastEval = Double.NEGATIVE_INFINITY;
    }

    /** One onset at time t (s); onsets closer than 50 ms to the previous one are merged. */
    void add(double t) {
        if (count > 0) {
            double prev = times[(head - 1 + RING) % RING];
            if (Math.abs(t - prev) < 0.05) {
                return;
            }
        }
        times[head] = t;
        head = (head + 1) % RING;
        count = Math.min(count + 1, RING);
    }

    /** Re-evaluates at time now (at most every 0.25 s). */
    void update(double now) {
        if (now - lastEval < 0.25) {
            return;
        }
        double elapsed = Double.isInfinite(lastEval) ? 0.25 : now - lastEval;
        lastEval = now;
        double decay = Math.exp(-elapsed / 4.0);
        int n = collect(now);
        float est = n >= 6 ? estimate(n) : 0f;
        float conf = est > 0f ? confidence(n, est) : 0f;
        boolean agrees = est > 0f && conf >= CONFIDENT && pending > 0f && Math.abs(est - pending) / pending < 0.04f;
        pending = est > 0f && conf >= CONFIDENT ? est : 0f;
        if (agrees) {
            if (bpm > 0f && Math.abs(est - bpm) / bpm < 0.06f) {
                bpm += 0.3f * (est - bpm);
            } else {
                bpm = est;
            }
            confidence += (conf - confidence) * (float) (1 - Math.exp(-elapsed / 1.0));
        } else {
            confidence *= (float) decay;
            if (confidence < UNKNOWN) {
                bpm = 0f;
            }
        }
    }

    /** Copies the onsets of the last WINDOW s (ascending) into work; returns their number. */
    private int collect(double now) {
        int n = 0;
        for (int i = count - 1; i >= 0; i--) {
            double t = times[(head - 1 - i + 2 * RING) % RING];
            if (now - t <= WINDOW && t <= now + 0.01) {
                work[n++] = t;
            }
        }
        return n;
    }

    private float estimate(int n) {
        java.util.Arrays.fill(hist, 0.0);
        for (int i = 0; i < n; i++) {
            for (int k = 1; k <= 4 && i + k < n; k++) {
                double d = work[i + k] - work[i];
                if (d < 0.1 || d > 2.0) {
                    continue;
                }
                double x = BINS_PER_OCT * Math.log(60.0 / d / MIN_BPM) / Math.log(2);
                int j0 = Math.max(0, (int) x - 3), j1 = Math.min(NB - 1, (int) x + 3);
                for (int j = j0; j <= j1; j++) {
                    double u = (j - x) / 1.2;
                    hist[j] += Math.exp(-0.5 * u * u) / k;
                }
            }
        }
        float best = 0f;
        double bestScore = 0;
        for (int b10 = 700; b10 <= 1800; b10++) {
            double b = b10 / 10.0;
            double sc = h(b) + 0.5 * h(b / 2) + 0.5 * h(2 * b) + 0.25 * h(4 * b) + 0.25 * h(b / 4);
            double oct = Math.log(b / 110.0) / Math.log(2);
            sc *= Math.exp(-0.5 * (oct / 0.9) * (oct / 0.9));
            if (sc > bestScore) {
                bestScore = sc;
                best = (float) b;
            }
        }
        return bestScore > 0 ? best : 0f;
    }

    private double h(double b) {
        if (b < MIN_BPM || b > MAX_BPM) {
            return 0;
        }
        double x = BINS_PER_OCT * Math.log(b / MIN_BPM) / Math.log(2);
        int j = (int) x;
        double f = x - j;
        return j + 1 < NB ? hist[j] * (1 - f) + hist[j + 1] * f : hist[Math.min(j, NB - 1)];
    }

    private static final double[] RATIOS = {0.25, 0.5, 1, 1.5, 2, 3, 4};

    private float confidence(int n, float b) {
        double p = 60.0 / b;
        int m = 0, tot = 0;
        for (int i = 0; i + 1 < n; i++) {
            double d = work[i + 1] - work[i];
            if (d < 0.05 || d > 2.5) {
                continue;
            }
            tot++;
            double r = d / p;
            for (double q : RATIOS) {
                if (Math.abs(r / q - 1) < 0.045) {
                    m++;
                    break;
                }
            }
        }
        return tot > 0 ? m / (float) tot : 0f;
    }
}
