package nl.neerdael.projectm.core.modes.engine;

import android.opengl.GLES20;

import java.util.HashMap;
import java.util.Map;

/**
 * Per-frame uniform values set by a mode's CPU logic (audio features, cameras, fly-over targets)
 * and uploaded to every pass that declares them. Values are plain floats; the array length
 * decides the GL call (W[64] and SP[16] go through glUniform1fv).
 */
final class UniformStore {
    private final Map<String, float[]> values = new HashMap<>();

    void clear() {
        values.clear();
    }

    void set(String name, float x) {
        float[] v = slot(name, 1);
        v[0] = x;
    }

    void set(String name, float x, float y) {
        float[] v = slot(name, 2);
        v[0] = x;
        v[1] = y;
    }

    void set(String name, float x, float y, float z) {
        float[] v = slot(name, 3);
        v[0] = x;
        v[1] = y;
        v[2] = z;
    }

    void set(String name, float x, float y, float z, float w) {
        float[] v = slot(name, 4);
        v[0] = x;
        v[1] = y;
        v[2] = z;
        v[3] = w;
    }

    /** Array uniform (W, SP): copies {@code count} values. */
    void setArray(String name, float[] src, int count) {
        float[] v = slot(name + "[]", count);
        System.arraycopy(src, 0, v, 0, Math.min(count, src.length));
    }

    /** Copies a stored vec4 (zeros when unset). */
    void get4(String name, float[] out) {
        float[] v = values.get(name);
        for (int i = 0; i < 4; i++) out[i] = v != null && i < v.length ? v[i] : 0f;
    }

    float get(String name) {
        float[] v = values.get(name);
        return v == null ? 0f : v[0];
    }

    private float[] slot(String name, int n) {
        float[] v = values.get(name);
        if (v == null || v.length != n) {
            v = new float[n];
            values.put(name, v);
        }
        return v;
    }

    /** Uploads every stored value the bound program uses. */
    void upload(GlProgram program) {
        for (Map.Entry<String, float[]> e : values.entrySet()) {
            String name = e.getKey();
            float[] v = e.getValue();
            if (name.endsWith("[]")) {
                int loc = program.loc(name.substring(0, name.length() - 2));
                if (loc >= 0) GLES20.glUniform1fv(loc, v.length, v, 0);
                continue;
            }
            int loc = program.loc(name);
            if (loc < 0) continue;
            switch (v.length) {
                case 1: GLES20.glUniform1f(loc, v[0]); break;
                case 2: GLES20.glUniform2f(loc, v[0], v[1]); break;
                case 3: GLES20.glUniform3f(loc, v[0], v[1], v[2]); break;
                default: GLES20.glUniform4f(loc, v[0], v[1], v[2], v[3]); break;
            }
        }
    }
}
