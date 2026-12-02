package com.example.projectm.visualizer;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Process;
import android.util.Log;

import nl.neerdael.projectm.core.modes.engine.CustomModeEngine;
import nl.neerdael.projectm.core.ProjectMJNI;

/** One blocking read worker per input; stopping unblocks reads, and the worker releases its recorder. */
final class PhonePcmCapture {
    interface Factory { AudioRecord create(); }
    static final int SAMPLE_RATE = 44100;
    private volatile boolean running = true;
    private AudioRecord recorder;
    private volatile String status = "Starting";
    private volatile long samples;

    static AudioFormat format() {
        return new AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
    }
    static int bufferSize() {
        return bufferSize(SAMPLE_RATE);
    }

    static int bufferSize(int rate) {
        int minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new IllegalStateException("Audio format unavailable");
        return Math.max(minimum, 8192);
    }
    static PhonePcmCapture microphone() {
        int rate = micRate();
        PhonePcmCapture capture = new PhonePcmCapture(() -> new AudioRecord(micSource(),
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize(rate)), null, rate);
        return capture;
    }
    /** Diagnostics: debug.projectmtv.micsource picks another AudioSource (e.g. 9 UNPROCESSED, 6 VOICE_RECOGNITION). */
    private static int micSource() {
        try {
            String v = ProjectMJNI.getSystemProperty("debug.projectmtv.micsource");
            if (v != null && v.matches("\\d{1,2}")) {
                Log.i("ProjectMTV", "Microphone source " + v + " (debug)");
                return Integer.parseInt(v);
            }
        } catch (RuntimeException | UnsatisfiedLinkError ignored) {
            // diagnostics only
        }
        return MediaRecorder.AudioSource.MIC;
    }

    /** Diagnostics: debug.projectmtv.testsignal 1 replaces the microphone samples with {@link TestSignal}. */
    private static TestSignal testSignal(int rate) {
        try {
            if ("1".equals(ProjectMJNI.getSystemProperty("debug.projectmtv.testsignal"))) {
                Log.i("ProjectMTV", "Test signal instead of the microphone (debug)");
                return new TestSignal(rate);
            }
        } catch (RuntimeException | UnsatisfiedLinkError ignored) {
            // diagnostics only
        }
        return null;
    }

    /** Diagnostics: debug.projectmtv.miclog 1 logs the input level, noise floor and gain about every 2 s. */
    private static boolean micLog() {
        try {
            return "1".equals(ProjectMJNI.getSystemProperty("debug.projectmtv.miclog"));
        } catch (RuntimeException | UnsatisfiedLinkError ignored) {
            return false;   // diagnostics only
        }
    }

    /** Diagnostics: debug.projectmtv.micrate picks another capture rate (e.g. 16000). */
    private static int micRate() {
        try {
            String v = ProjectMJNI.getSystemProperty("debug.projectmtv.micrate");
            if (v != null && v.matches("\\d{4,5}")) return Integer.parseInt(v);
        } catch (RuntimeException | UnsatisfiedLinkError ignored) {
            // diagnostics only
        }
        return SAMPLE_RATE;
    }

    private final int sampleRate;

    PhonePcmCapture(Factory factory, Runnable failed) {
        this(factory, failed, SAMPLE_RATE);
    }

    PhonePcmCapture(Factory factory, Runnable failed, int sampleRate) {
        this.sampleRate = sampleRate;
        new Thread(() -> read(factory, failed), "PhoneAudioCapture").start();
    }
    private void read(Factory factory, Runnable failed) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        AudioRecord created = null;
        try {
            created = factory.create();
            synchronized (this) {
                if (!running) return;
                if (created.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("Audio input unavailable");
                recorder = created;
                created.startRecording();
                if (created.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                    throw new IllegalStateException("Audio input did not start");
                status = "Listening";
            }
            int rate = sampleRate;
            short[] pcm = new short[1024];
            PcmWaveform.Gain gain = new PcmWaveform.Gain();
            long blocks = 0;
            byte[] waveform = new byte[pcm.length];
            short[] gained = new short[pcm.length];
            TestSignal test = testSignal(rate);
            boolean log = micLog();   // read once per capture, not per block
            while (running) {
                int count = created.read(pcm, 0, pcm.length);
                if (!running) break;
                if (count <= 0) throw new IllegalStateException("Audio read failed: " + count);
                if (test != null) test.fill(pcm, count);   // diagnostics: synthetic music instead of the mic
                gain.apply(pcm, gained, count);
                // projectM and our styles both get the gained signal; the tap also gets the gain, so the
                // styles' volume is measured before it (how loud the room really is)
                CustomModeEngine.audioTap().addPcm16(gained, count, rate, gain.gain());
                PcmWaveform.convert(gained, waveform, count);
                if (log && ++blocks % 86 == 0) {  // about every 2 s: what the input really hears
                    long sq = 0;
                    int peak = 0;
                    for (int i = 0; i < count; i++) {
                        sq += (long) pcm[i] * pcm[i];
                        peak = Math.max(peak, Math.abs((int) pcm[i]));
                    }
                    double rms = Math.sqrt(sq / (double) count);
                    Log.i("ProjectMTV", String.format(java.util.Locale.US,
                            "MIC peak=%d rms=%.1f (%.1f dBFS) floor=%.1f dBFS gain=%.0f (%.0f dB) rate=%d",
                            peak, rms, 20 * Math.log10(Math.max(rms, 0.1) / 32767), 20 * Math.log10(gain.noiseFloor() / 32767),
                            gain.gain(), 20 * Math.log10(gain.gain()), rate));
                }
                synchronized (this) {
                    if (!running) break;
                    ProjectMJNI.addWaveform(waveform, count);
                    samples += count;
                }
            }
        } catch (RuntimeException error) {
            if (running) {
                status = "Unavailable";
                Log.w("ProjectMTV", "Phone audio input unavailable", error);
                if (failed != null) failed.run();
            }
        } finally {
            synchronized (this) {
                running = false;
                recorder = null;
                if (created != null) created.release();
            }
        }
    }
    synchronized void stop() {
        running = false;
        if (recorder != null) {
            try { recorder.stop(); } catch (RuntimeException ignored) { /* worker releases it */ }
        }
    }
    String status() { return status; }
    long samples() { return samples; }
}
