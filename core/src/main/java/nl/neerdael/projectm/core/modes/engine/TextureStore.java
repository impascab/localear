package nl.neerdael.projectm.core.modes.engine;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.opengl.GLES20;
import android.util.Log;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Mode textures from the APK assets: decoded on a background thread, uploaded (one per frame) on
 * the GL thread. A texture is "OK" once uploaded; shaders get a matching *OK flag and fall back
 * to procedural content until then.
 */
public final class TextureStore {
    private static final String TAG = "CustomModeEngine";
    private static final int GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE;

    /** How one texture is sampled. */
    public static final class Spec {
        public final String asset;
        public final boolean singleChannel;
        public final boolean repeatS;
        public final boolean repeatT;
        public final boolean mipmaps;
        public final boolean linear;

        public Spec(String asset, boolean singleChannel, boolean repeatS, boolean repeatT, boolean mipmaps) {
            this(asset, singleChannel, repeatS, repeatT, mipmaps, true);
        }

        public Spec(String asset, boolean singleChannel, boolean repeatS, boolean repeatT, boolean mipmaps,
                    boolean linear) {
            this.linear = linear;
            this.asset = asset;
            this.singleChannel = singleChannel;
            this.repeatS = repeatS;
            this.repeatT = repeatT;
            this.mipmaps = mipmaps;
        }
    }

    private static final class Entry {
        final Spec spec;
        final AtomicReference<Pixels> decoded = new AtomicReference<>();
        volatile boolean failed;
        int texture;  // GL thread only
        Entry(Spec spec) {
            this.spec = spec;
        }
    }

    /** Decoded texels, ready for glTexImage2D (prepared off the GL thread). */
    private static final class Pixels {
        int w, h;
        boolean luminance;
        ByteBuffer data;
    }

    private final AssetManager assets;
    private final Map<String, Entry> entries = new HashMap<>();
    private final ExecutorService decoder = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ModeTextureDecode");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private boolean anisotropic;
    private boolean anisotropyChecked;

    public TextureStore(AssetManager assets) {
        this.assets = assets;
    }

    /** GL thread: starts decoding a texture if it is not known yet. */
    public void request(Spec spec) {
        if (entries.containsKey(spec.asset)) return;
        final Entry entry = new Entry(spec);
        entries.put(spec.asset, entry);
        decoder.execute(() -> {
            try (InputStream in = assets.open(spec.asset)) {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                options.inScaled = false;
                // Data textures (meshes, lookup tables) must keep exact bytes: no premultiplied alpha.
                options.inPremultiplied = false;
                Bitmap bitmap = BitmapFactory.decodeStream(in, null, options);
                if (bitmap == null) throw new java.io.IOException("undecodable");
                Pixels px = new Pixels();
                px.w = bitmap.getWidth();
                px.h = bitmap.getHeight();
                px.luminance = spec.singleChannel;
                int[] argb = new int[px.w * px.h];
                bitmap.getPixels(argb, 0, px.w, 0, 0, px.w, px.h);
                bitmap.recycle();
                // Bitmap rows run top-down, like the browser's texImage2D without UNPACK_FLIP_Y.
                if (px.luminance) {
                    px.data = ByteBuffer.allocateDirect(argb.length).order(ByteOrder.nativeOrder());
                    for (int p : argb) px.data.put((byte) ((p >> 16) & 0xff));
                } else {
                    px.data = ByteBuffer.allocateDirect(argb.length * 4).order(ByteOrder.nativeOrder());
                    for (int p : argb) {
                        px.data.put((byte) (p >> 16)).put((byte) (p >> 8)).put((byte) p).put((byte) (p >>> 24));
                    }
                }
                px.data.position(0);
                entry.decoded.set(px);
            } catch (Exception | OutOfMemoryError e) {
                entry.failed = true;
                Log.w(TAG, "Texture " + spec.asset + " unavailable: " + e);
            }
        });
    }

    /** GL thread: uploads at most one decoded texture (keeps frames smooth); true if it did. */
    public boolean pump() {
        for (Entry entry : entries.values()) {
            Pixels px = entry.decoded.getAndSet(null);
            if (px == null) continue;
            upload(entry, px);
            return entry.texture != 0;
        }
        return false;
    }

    /** GL thread: the texture name, or 0 while it is not uploaded. */
    public int texture(String asset) {
        Entry entry = entries.get(asset);
        return entry == null ? 0 : entry.texture;
    }

    /** True while any requested texture is still decoding or waiting for upload. */
    public boolean pending() {
        for (Entry entry : entries.values()) {
            if (entry.texture == 0 && !entry.failed) return true;
        }
        return false;
    }

    private void upload(Entry entry, Pixels px) {
        long start = System.nanoTime();
        int[] name = new int[1];
        GLES20.glGenTextures(1, name, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, name[0]);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
        int w = px.w, h = px.h;
        // LUMINANCE (not R8): the browser uploads grey images as RGBA with r=g=b, and shaders
        // may read .rgb as well as .r.
        int fmt = px.luminance ? GLES20.GL_LUMINANCE : GLES20.GL_RGBA;
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, fmt, w, h, 0, fmt, GLES20.GL_UNSIGNED_BYTE, px.data);
        if (entry.spec.mipmaps) GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
        boolean lin = entry.spec.linear;
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, entry.spec.mipmaps
                ? (lin ? GLES20.GL_LINEAR_MIPMAP_LINEAR : GLES20.GL_NEAREST_MIPMAP_NEAREST)
                : (lin ? GLES20.GL_LINEAR : GLES20.GL_NEAREST));
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                lin ? GLES20.GL_LINEAR : GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S,
                entry.spec.repeatS ? GLES20.GL_REPEAT : GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T,
                entry.spec.repeatT ? GLES20.GL_REPEAT : GLES20.GL_CLAMP_TO_EDGE);
        if (entry.spec.mipmaps && hasAnisotropy()) {
            GLES20.glTexParameterf(GLES20.GL_TEXTURE_2D, GL_TEXTURE_MAX_ANISOTROPY_EXT, 4f);
        }
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        int error = GLES20.glGetError();
        if (error != GLES20.GL_NO_ERROR) {
            Log.w(TAG, "Texture " + entry.spec.asset + " upload GL error 0x" + Integer.toHexString(error));
            GLES20.glDeleteTextures(1, name, 0);
            entry.failed = true;
            return;
        }
        entry.texture = name[0];
        Log.i(TAG, String.format(java.util.Locale.US, "Texture %s %dx%d%s uploaded in %.0f ms",
                entry.spec.asset, w, h, entry.spec.singleChannel ? " R8" : "", (System.nanoTime() - start) / 1e6));
    }

    private boolean hasAnisotropy() {
        if (!anisotropyChecked) {
            anisotropyChecked = true;
            String ext = GLES20.glGetString(GLES20.GL_EXTENSIONS);
            anisotropic = ext != null && ext.contains("GL_EXT_texture_filter_anisotropic");
        }
        return anisotropic;
    }

    /** GL thread: deletes textures not in {@code keep} (another style no longer needs them). */
    public void retainOnly(java.util.Set<String> keep) {
        java.util.Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Entry entry = it.next().getValue();
            if (keep.contains(entry.spec.asset)) continue;
            if (entry.texture != 0) GLES20.glDeleteTextures(1, new int[]{entry.texture}, 0);
            entry.decoded.set(null);
            it.remove();
        }
    }

    /** GL thread: deletes every texture (the GL context is about to go, or memory is short). */
    public void release() {
        for (Entry entry : entries.values()) {
            if (entry.texture != 0) GLES20.glDeleteTextures(1, new int[]{entry.texture}, 0);
            entry.decoded.set(null);
        }
        entries.clear();
    }

    /** Forget GL names after the context was lost (they are invalid, not deletable). */
    public void onContextLost() {
        entries.clear();
    }
}
