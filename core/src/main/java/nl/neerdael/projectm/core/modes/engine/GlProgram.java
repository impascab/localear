package nl.neerdael.projectm.core.modes.engine;

import android.opengl.GLES20;
import android.opengl.GLES30;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

/**
 * One linked GLES 3.0 program (full-screen-triangle vertex shader + a fragment shader) with a
 * uniform-location cache and an on-disk program binary cache. Must be used on the GL thread.
 */
public final class GlProgram {
    private static final String TAG = "CustomModeEngine";

    /** Full-screen triangle from gl_VertexID; no vertex buffers (an empty VAO is bound). */
    public static final String VERTEX_SHADER = "#version 300 es\n"
            + "void main(){ vec2 p=vec2((gl_VertexID<<1)&2, gl_VertexID&2); gl_Position=vec4(p*2.-1.,0.,1.); }";

    private final int id;
    private final String name;
    private final Map<String, Integer> uniforms = new HashMap<>();
    /** Whether the program came from the binary cache (for logging). */
    public final boolean fromCache;

    private GlProgram(int id, String name, boolean fromCache) {
        this.id = id;
        this.name = name;
        this.fromCache = fromCache;
    }

    public int id() {
        return id;
    }

    public String name() {
        return name;
    }

    /** Cached uniform location; -1 when the program does not use it. */
    public int loc(String uniform) {
        Integer cached = uniforms.get(uniform);
        if (cached != null) return cached;
        int location = GLES20.glGetUniformLocation(id, uniform);
        uniforms.put(uniform, location);
        return location;
    }

    public void use() {
        GLES20.glUseProgram(id);
    }

    public void release() {
        GLES20.glDeleteProgram(id);
    }

    /**
     * Builds a program, trying the binary cache first. Returns null (and logs the info log) when
     * compiling or linking fails.
     *
     * @param cacheDir directory for program binaries (e.g. codeCacheDir/mode-programs), or null
     * @param driverKey GL_RENDERER + GL_VERSION, so a driver update invalidates the cache
     */
    public static GlProgram build(String name, String fragmentSource, File cacheDir, String driverKey) {
        return build(name, VERTEX_SHADER, fragmentSource, cacheDir, driverKey);
    }

    /** Same with a custom vertex shader (geometry passes). */
    public static GlProgram build(String name, String vertexSource, String fragmentSource, File cacheDir,
                                  String driverKey) {
        File cacheFile = null;
        if (cacheDir != null) {
            cacheFile = new File(cacheDir, sha1(driverKey + "\n" + vertexSource + "\n" + fragmentSource) + ".bin");
            GlProgram cached = loadBinary(name, cacheFile);
            if (cached != null) return cached;
        }
        long start = System.nanoTime();
        int vs = compile(GLES20.GL_VERTEX_SHADER, vertexSource, name);
        int fs = compile(GLES20.GL_FRAGMENT_SHADER, fragmentSource, name);
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES20.glDeleteShader(vs);
            if (fs != 0) GLES20.glDeleteShader(fs);
            return null;
        }
        int program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        if (cacheFile != null) {
            GLES30.glProgramParameteri(program, GLES30.GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GLES20.GL_TRUE);
        }
        GLES20.glLinkProgram(program);
        GLES20.glDetachShader(program, vs);
        GLES20.glDetachShader(program, fs);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        int[] status = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
        if (status[0] == 0) {
            Log.e(TAG, "Link failed (" + name + "): " + GLES20.glGetProgramInfoLog(program));
            GLES20.glDeleteProgram(program);
            return null;
        }
        Log.i(TAG, String.format(java.util.Locale.US, "Program %s compiled in %.0f ms", name,
                (System.nanoTime() - start) / 1e6));
        if (cacheFile != null) saveBinary(program, cacheFile);
        return new GlProgram(program, name, false);
    }

    private static int compile(int type, String source, String name) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) {
            Log.e(TAG, "Compile failed (" + name + ", "
                    + (type == GLES20.GL_VERTEX_SHADER ? "vertex" : "fragment") + "): "
                    + GLES20.glGetShaderInfoLog(shader));
            GLES20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }

    private static GlProgram loadBinary(String name, File file) {
        if (!file.isFile() || file.length() < 8 || file.length() > 64L << 20) return null;
        byte[] data = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) return null;
                off += n;
            }
        } catch (IOException e) {
            return null;
        }
        ByteBuffer header = ByteBuffer.wrap(data, 0, 4).order(ByteOrder.LITTLE_ENDIAN);
        int format = header.getInt();
        ByteBuffer binary = ByteBuffer.allocateDirect(data.length - 4).order(ByteOrder.nativeOrder());
        binary.put(data, 4, data.length - 4);
        binary.position(0);
        int program = GLES20.glCreateProgram();
        GLES30.glProgramBinary(program, format, binary, data.length - 4);
        int[] status = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
        while (GLES20.glGetError() != GLES20.GL_NO_ERROR) { /* drain a rejected-binary error */ }
        if (status[0] == 0) {
            GLES20.glDeleteProgram(program);
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            return null;
        }
        return new GlProgram(program, name, true);
    }

    private static void saveBinary(int program, File file) {
        int[] length = new int[1];
        GLES20.glGetProgramiv(program, GLES30.GL_PROGRAM_BINARY_LENGTH, length, 0);
        if (length[0] <= 0) return;
        ByteBuffer binary = ByteBuffer.allocateDirect(length[0]).order(ByteOrder.nativeOrder());
        IntBuffer outLength = IntBuffer.allocate(1);
        IntBuffer format = IntBuffer.allocate(1);
        GLES30.glGetProgramBinary(program, length[0], outLength, format, binary);
        if (GLES20.glGetError() != GLES20.GL_NO_ERROR || outLength.get(0) <= 0) return;
        byte[] out = new byte[4 + outLength.get(0)];
        ByteBuffer.wrap(out, 0, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(format.get(0));
        binary.position(0);
        binary.get(out, 4, outLength.get(0));
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return;
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream os = new FileOutputStream(tmp)) {
            os.write(out);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(file);
    }

    static String sha1(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest(text.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format(java.util.Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode());
        }
    }
}
