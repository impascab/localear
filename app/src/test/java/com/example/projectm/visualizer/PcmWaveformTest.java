package com.example.projectm.visualizer;

import org.junit.Test;
import static org.junit.Assert.*;

public class PcmWaveformTest {
    @Test public void signedPcmUsesTheExistingUnsignedEngineFormat() {
        short[] pcm = {Short.MIN_VALUE, -256, -1, 0, 255, 256, Short.MAX_VALUE};
        byte[] waveform = new byte[pcm.length];
        PcmWaveform.convert(pcm, waveform, pcm.length);
        assertArrayEquals(new byte[]{0, 127, 127, (byte)128, (byte)128, (byte)129, (byte)255}, waveform);
    }
    @Test public void onlyTheReadSamplesAreConverted() {
        byte[] waveform = {42, 42, 42};
        PcmWaveform.convert(new short[]{0, 32767, -32768}, waveform, 1);
        assertArrayEquals(new byte[]{(byte)128, 42, 42}, waveform);
    }
    private static short[] noise(int n, int amplitude, long seed) {
        java.util.Random r = new java.util.Random(seed);
        short[] pcm = new short[n];
        for (int i = 0; i < n; i++) pcm[i] = (short) Math.round(r.nextGaussian() * amplitude);
        return pcm;
    }

    private static short[] tone(int n, int amplitude, int offset) {
        short[] pcm = new short[n];
        for (int i = 0; i < n; i++) pcm[i] = (short) Math.round(amplitude * Math.sin((offset + i) * 2 * Math.PI * 440 / 44100));
        return pcm;
    }

    private static double rms8(byte[] waveform) {
        double sum = 0;
        for (byte b : waveform) { double s = ((b & 0xff) - 128) / 128.0; sum += s * s; }
        return Math.sqrt(sum / waveform.length);
    }

    @Test public void quietMusicOverAQuietFloorBecomesClearlyAudible() {
        // TV mic: floor about -80 dBFS (RMS 3), music about -65 dBFS (RMS ~18)
        PcmWaveform.Gain gain = new PcmWaveform.Gain();
        byte[] waveform = new byte[1024];
        for (int b = 0; b < 300; b++) gain.convert(noise(1024, 3, b), waveform, 1024);  // silence first
        assertTrue("silence " + rms8(waveform), rms8(waveform) < 0.02);
        for (int b = 0; b < 300; b++) {
            short[] music = tone(1024, 25, b * 1024);
            short[] n = noise(1024, 3, 1000 + b);
            for (int i = 0; i < 1024; i++) music[i] += n[i];
            gain.convert(music, waveform, 1024);
        }
        assertTrue("music " + rms8(waveform), rms8(waveform) > 0.1);
        assertTrue(gain.gain() > 100 && gain.gain() <= PcmWaveform.Gain.MAX_GAIN);
    }
    @Test public void silenceStaysNearZero() {
        PcmWaveform.Gain gain = new PcmWaveform.Gain();
        byte[] waveform = new byte[1024];
        for (int b = 0; b < 2000; b++) gain.convert(noise(1024, 3, b), waveform, 1024);
        assertTrue("silence " + rms8(waveform), rms8(waveform) < 0.02);
    }
    @Test public void loudInputPassesUnchanged() {
        PcmWaveform.Gain gain = new PcmWaveform.Gain();
        short[] pcm = {Short.MIN_VALUE, -256, -1, 0, 255, 256, Short.MAX_VALUE};
        byte[] waveform = new byte[pcm.length];
        gain.convert(pcm, waveform, pcm.length);
        assertArrayEquals(new byte[]{0, 127, 127, (byte)128, (byte)128, (byte)129, (byte)255}, waveform);
    }
    @Test public void amplifiedPeaksNeverWrapAround() {
        PcmWaveform.Gain gain = new PcmWaveform.Gain();
        short[] out = new short[1024];
        for (int b = 0; b < 300; b++) gain.apply(noise(1024, 3, b), out, 1024);
        // a sudden loud burst after a quiet stretch: soft-limited, same sign, no overflow
        short[] burst = tone(1024, 20000, 0);
        gain.apply(burst, out, 1024);
        for (int i = 0; i < 1024; i++) {
            assertTrue(Math.abs((int) out[i]) <= 32767);
            assertTrue(burst[i] == 0 || Integer.signum(out[i]) == Integer.signum(burst[i]) || out[i] == 0);
        }
    }

    @org.junit.After public void resetSensitivity() {
        PcmWaveform.Gain.sensitivity = PcmWaveform.Gain.SENSITIVITY_AUTO;
    }

    /** Learn a -80 dBFS room, then play music only about 6.6 dB above it; the output level. */
    private static double barelyAboveTheRoom(int level) {
        PcmWaveform.Gain.sensitivity = level;
        PcmWaveform.Gain gain = new PcmWaveform.Gain();
        byte[] waveform = new byte[1024];
        for (int b = 0; b < 300; b++) gain.convert(noise(1024, 3, b), waveform, 1024);
        for (int b = 0; b < 300; b++) {
            short[] music = tone(1024, 8, b * 1024);
            short[] n = noise(1024, 3, 1000 + b);
            for (int i = 0; i < 1024; i++) music[i] += n[i];
            gain.convert(music, waveform, 1024);
        }
        return rms8(waveform);
    }

    @Test public void higherSensitivityLetsVeryQuietMusicThrough() {
        double low = barelyAboveTheRoom(0), auto = barelyAboveTheRoom(1), high = barelyAboveTheRoom(2), max = barelyAboveTheRoom(3);
        assertTrue("auto gates it " + auto, auto < 0.05);
        assertTrue("low gates it " + low, low <= auto);
        assertTrue("high passes it " + high, high > 0.1);
        assertTrue("max passes it " + max, max > 0.1);
    }

    @Test public void maxSensitivityBoostsEvenARoomWithoutMusic() {
        PcmWaveform.Gain.sensitivity = 3;
        PcmWaveform.Gain gain = new PcmWaveform.Gain();
        byte[] waveform = new byte[1024];
        for (int b = 0; b < 500; b++) gain.convert(noise(1024, 3, b), waveform, 1024);
        assertTrue("room noise shows " + rms8(waveform), rms8(waveform) > 0.05);   // Auto keeps it under 0.02
    }

    @Test public void lowSensitivityCapsTheGain() {
        PcmWaveform.Gain.sensitivity = 0;
        PcmWaveform.Gain gain = new PcmWaveform.Gain();
        byte[] waveform = new byte[1024];
        for (int b = 0; b < 300; b++) gain.convert(noise(1024, 1, b), waveform, 1024);   // a very quiet room
        for (int b = 0; b < 600; b++) {   // music that Auto would raise about 580x
            short[] music = tone(1024, 25, b * 1024);
            short[] n = noise(1024, 1, 1000 + b);
            for (int i = 0; i < 1024; i++) music[i] += n[i];
            gain.convert(music, waveform, 1024);
        }
        assertTrue("gain " + gain.gain(), gain.gain() <= 256f && gain.gain() > 100f);
    }

    @Test public void musicPlayingWhenTheCaptureOpensIsNotLearntAsTheFloor() {
        PcmWaveform.Gain gain = new PcmWaveform.Gain();
        short[] out = new short[1024];
        gain.apply(tone(1024, 3000, 0), out, 1024);   // the very first block is music (-24 dBFS)
        assertTrue("floor " + gain.noiseFloor(), gain.noiseFloor() <= PcmWaveform.Gain.FLOOR_SEED_MAX + 1e-3f);
        assertEquals(-70.0, 20 * Math.log10(PcmWaveform.Gain.FLOOR_SEED_MAX / 32767.0), 0.01);
        // a quiet room is learnt as it is
        PcmWaveform.Gain room = new PcmWaveform.Gain();
        room.apply(noise(1024, 3, 1), out, 1024);
        assertEquals(3f, room.noiseFloor(), 0.5f);
        // the music goes on: it is well above the floor, so the gate opens and the gain stays moderate
        for (int b = 1; b < 200; b++) gain.apply(tone(1024, 3000, b * 1024), out, 1024);
        assertTrue("gain " + gain.gain(), gain.gain() > 1f && gain.gain() < 10f);
        assertTrue("floor " + gain.noiseFloor(), gain.noiseFloor() < 20f);
    }

    @Test public void unknownStoredLevelsFallBackToAuto() {
        assertEquals(PcmWaveform.Gain.SENSITIVITY_AUTO, PcmWaveform.Gain.clampSensitivity(-1));
        assertEquals(PcmWaveform.Gain.SENSITIVITY_AUTO, PcmWaveform.Gain.clampSensitivity(9));
        assertEquals(2, PcmWaveform.Gain.clampSensitivity(2));
    }
}
