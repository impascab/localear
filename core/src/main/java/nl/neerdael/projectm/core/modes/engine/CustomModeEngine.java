package nl.neerdael.projectm.core.modes.engine;

import android.content.Context;
import android.content.res.AssetManager;
import android.opengl.GLES20;
import android.opengl.GLES30;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Our own visualizer styles ("modes"): GLES 3.0 full-screen shader passes that share projectM's
 * GL context. {@link nl.neerdael.projectm.core.VisualizerRenderer} asks {@link #drawFrame} first
 * on every frame; while no style is selected it returns false and projectM renders as before.
 *
 * Pipeline per frame (as in the HTML preview harness, docs/cleanroom/preview/index.html):
 * optional height-map pre-pass, optional feedback step (ping-pong, sampler P = previous frame),
 * composite at the style's render scale into a mipmapped texture, and a bloom/tone-map pass to
 * framebuffer 0. Programs, textures and per-mode settings come from assets/modes/modes.json,
 * generated from the styles' design workspace, which is kept outside this repository.
 *
 * Threading: {@link #select} and {@link #modes} may be called from any thread; everything else
 * runs on the GL thread.
 */
public final class CustomModeEngine {
    private static final String TAG = "CustomModeEngine";
    private static final String DIR = "modes/";
    /** Mode time wraps here (a multiple of every style's period) to keep float precision. */
    private static final float TIME_WRAP = 3840f;
    private static final int HM_TEXTURE = 1024;
    /** Styles to leave out of the app at run time (none: the extractor ships only the kept styles). */
    private static final Set<String> EXCLUDED = new HashSet<>();
    /** Bloom is computed at 1/BLOOM_DIV of the output size (it is a wide blur) and upsampled. */
    private static final int BLOOM_DIV = 4;
    private volatile int bloomDiv = BLOOM_DIV;

    /** Diagnostics: bloom grid divisor (2 = half size, 4 = quarter size). */
    public void setBloomDivisor(int div) {
        if (div >= 1 && div <= 8) bloomDiv = div;
    }
    private static final int GL_RGBA16F = 0x881A;

    /** Shown to the UI: one style. */
    public static final class ModeInfo {
        public final String id;
        public final String name;
        public final String family;
        /** Minimum (aligned) showing time; 0 when the style has none. */
        public final int minDurationSeconds;

        ModeInfo(String id, String name, String family, int minDurationSeconds) {
            this.id = id;
            this.name = name;
            this.family = family;
            this.minDurationSeconds = minDurationSeconds;
        }
    }

    /** Callbacks arrive on the GL thread; hand them to the UI thread. */
    public interface Listener {
        /** Caption text (e.g. a landmark name) and opacity 0..1; empty text hides it. */
        void onCaption(String text, float alpha);

        /** A style could not be built (shader compile/link failure, missing asset). */
        void onModeFailed(String modeId);
    }

    static final class TextureDef {
        String uniform;
        int unit;
        String okUniform;  // "EOK", "XOK.x", ... or null
        TextureStore.Spec spec;
    }

    /** An offscreen full-screen pass rendered before the composite ("layers" in modes.json). */
    static final class LayerDef {
        String name;
        String entry;
        int fixedW, fixedH;     // "size": [W,H]; 0 when relative
        float scale = 1f;       // "scale": relative to the composite size
        String format = "RGBA16F";
        int interval;           // 0 = once, 1 = always, N = every N frames
        boolean persist;
        boolean linear = true;
        int wrap = GLES20.GL_CLAMP_TO_EDGE;
        boolean mipmaps;
        int unit;
        String uniform;
    }

    /** An attribute-less instanced draw into the composite after the comp pass ("geometry"). */
    static final class GeomDef {
        String vs;
        String fs;
        int prim = GLES20.GL_TRIANGLE_STRIP;
        int verts;
        int instances;
        boolean depthTest;
        boolean depthWrite = true;
        String blend = "none";
        String cull = "none";
        String target;          // layer name: drawn in the layer phase into that layer
        int targetLayer = -1;   // -1 composite, TARGET_FB the new feedback frame, else a layer index
        // "extraTargets": more layers (same size as the target) written at the same time through
        // outputs o1, o2.. (multiple render targets; the FS is built with #define MRT 1)
        int[] extraLayers = new int[0];
        int mrtFbo;             // cached framebuffer with all the targets attached
        int[] mrtTex = new int[0];
    }

    static final int TARGET_FB = -2;

    static final class ModeDef {
        ModeInfo info;
        boolean christmas;
        String common;
        String post;
        String source;
        boolean feedback;
        String compEntry;
        boolean heightMap;
        int heightMapSize;
        float bloom;
        float expo;
        float renderScale;
        String logic;
        boolean label;
        List<TextureDef> textures = new ArrayList<>();
        List<LayerDef> layers = new ArrayList<>();
        List<GeomDef> geometry = new ArrayList<>();
        boolean needsDepth;
        String fbFormat;   // "fbFormat": RGBA16F (default) | R11F_G11F_B10F | RGBA8
    }

    private static final class Programs {
        GlProgram fb;
        GlProgram comp;
        GlProgram hm;
        GlProgram post;   // final: composite + upsampled bloom, tone map, vignette, dither
        GlProgram bloom;  // the original wide bloom sum, at reduced size
        GlProgram[] layers = new GlProgram[0];
        GlProgram[] geometry = new GlProgram[0];
    }

    private final Context context;
    private final AssetManager assets;
    private final List<ModeInfo> modeInfos;
    private final Map<String, ModeDef> defs = new HashMap<>();
    private final Map<String, String> wrappers = new HashMap<>();
    private final Set<String> failed = Collections.synchronizedSet(new HashSet<>());
    private final Map<String, String> sourceCache = new HashMap<>();
    private volatile String requested;
    private volatile Listener listener;
    private volatile String renderSize = "-";
    private volatile float audioLevel;

    // GL thread state
    private final TextureStore textures;
    private final UniformStore uniforms = new UniformStore();
    private final Map<String, Programs> programs = new HashMap<>();
    private final Map<String, GlProgram> postPrograms = new HashMap<>();
    private final ModeLogicHost logicHost;
    private String active;
    private ModeDef activeDef;
    private boolean contextReady;
    private boolean packedFloat;
    private int compFormat;
    private int fbFormatCur;
    private volatile String fbFormatOverride;
    private volatile String compFormatOverride;

    /** Diagnostics: force feedback / composite formats (RGBA16F, R11F_G11F_B10F, RGBA8). */
    public void setFormatOverrides(String feedback, String composite) {
        fbFormatOverride = feedback == null || feedback.isEmpty() ? null : feedback;
        compFormatOverride = composite == null || composite.isEmpty() ? null : composite;
    }

    /** Layer storage: RGBA32F needs EXT_color_buffer_float (else RGBA16F), RGBA16F a float buffer. */
    private int layerFormat(String name) {
        if ("RGBA32F".equalsIgnoreCase(name)) {
            return packedFloat ? GLES30.GL_RGBA32F : (halfFloat ? GL_RGBA16F : GLES30.GL_RGBA8);
        }
        if ("RGBA8".equalsIgnoreCase(name)) return GLES30.GL_RGBA8;
        return halfFloat ? GL_RGBA16F : GLES30.GL_RGBA8;
    }

    private int format(String name, int fallback) {
        if (name == null) return fallback;
        switch (name.toUpperCase(Locale.US)) {
            case "R11F_G11F_B10F": return packedFloat ? GLES30.GL_R11F_G11F_B10F : fallback;
            case "RGBA8": return GLES30.GL_RGBA8;
            case "RGBA16F": return halfFloat ? GL_RGBA16F : GLES30.GL_RGBA8;
            default: return fallback;
        }
    }
    private int maxUnits = 16;
    private int bloomUnit = 15;
    private int vao;
    private int internalFormat;
    private boolean halfFloat;
    private final int[] fbTex = new int[2];
    private final int[] fbFbo = new int[2];
    private int fbW, fbH;
    private int current;
    private int compTex, compFbo, compW, compH;
    private int hmTex, hmFbo;
    private long lastFrameNanos;
    private double modeTime;
    private String driverKey = "";
    private File programCache;
    private final File devDir;
    private String lastCaption = "";
    private float lastCaptionAlpha = -1f;
    private long lastCaptionNanos;

    public CustomModeEngine(Context context) {
        this.context = context.getApplicationContext();
        this.assets = this.context.getAssets();
        this.textures = new TextureStore(assets);
        File dev = null;
        try {
            // Development: adb shell setprop debug.projectmtv.modedev 1 reads shader / manifest text from
            // <external files>/modes-dev/ first (adb push changed files there, restart the app; no rebuild)
            if ("1".equals(nl.neerdael.projectm.core.ProjectMJNI.getSystemProperty("debug.projectmtv.modedev"))) {
                dev = this.context.getExternalFilesDir("modes-dev");
                Log.i(TAG, "Style sources: " + dev + " before the APK assets (debug.projectmtv.modedev)");
            }
        } catch (RuntimeException | UnsatisfiedLinkError ignored) {
            // diagnostics only
        }
        devDir = dev;
        List<ModeInfo> infos = new ArrayList<>();
        try {
            JSONObject manifest = new JSONObject(readAsset(DIR + "modes.json"));
            JSONObject wrap = manifest.getJSONObject("wrappers");
            for (java.util.Iterator<String> it = wrap.keys(); it.hasNext(); ) {
                String key = it.next();
                wrappers.put(key, wrap.getString(key));
            }
            JSONArray modes = manifest.getJSONArray("modes");
            for (int i = 0; i < modes.length(); i++) {
                if (EXCLUDED.contains(modes.getJSONObject(i).optString("id"))) continue;
                ModeDef def = parseMode(modes.getJSONObject(i));
                defs.put(def.info.id, def);
                infos.add(def.info);
            }
        } catch (IOException | JSONException e) {
            Log.w(TAG, "No styles: " + e);
        }
        modeInfos = Collections.unmodifiableList(infos);
        logicHost = new ModeLogicHost();
        Log.i(TAG, modeInfos.size() + " styles in the manifest");
    }

    private static ModeDef parseMode(JSONObject m) throws JSONException {
        ModeDef def = new ModeDef();
        int min = (int) Math.ceil(m.optDouble("alignedDuration", m.optDouble("minDuration", 0)));
        if (min < 0 || Double.isNaN(m.optDouble("alignedDuration", 0))) min = 0;
        def.info = new ModeInfo(m.getString("id"), m.getString("name"), m.optString("family", ""), min);
        def.christmas = "christmas".equals(m.optString("page"));
        def.common = m.getString("common");
        def.post = m.getString("post");
        def.source = m.getString("source");
        JSONObject passes = m.getJSONObject("passes");
        def.feedback = passes.optBoolean("feedback", false);
        def.compEntry = passes.optString("comp", "compPass");
        def.heightMap = !passes.isNull("hm") && passes.has("hm");
        def.heightMapSize = passes.optInt("heightmapSize", 768);
        def.fbFormat = m.optString("fbFormat", "RGBA16F");
        def.bloom = (float) m.optDouble("bloom", 0.8);
        def.expo = (float) m.optDouble("expo", 1.0);
        def.renderScale = (float) m.getJSONObject("renderScale").optDouble("default", 1.0);
        def.logic = m.optString("logic", "DefaultLogic");
        def.label = m.optBoolean("label", false);
        JSONArray tex = m.optJSONArray("textures");
        if (tex != null) {
            for (int i = 0; i < tex.length(); i++) {
                JSONObject t = tex.getJSONObject(i);
                TextureDef td = new TextureDef();
                td.uniform = t.getString("uniform");
                td.unit = t.getInt("unit");
                td.okUniform = t.isNull("okUniform") ? null : t.optString("okUniform", null);
                td.spec = new TextureStore.Spec(DIR + t.getString("file"), t.optBoolean("singleChannel", false),
                        !"CLAMP_TO_EDGE".equals(t.optString("wrapS", "REPEAT")),
                        !"CLAMP_TO_EDGE".equals(t.optString("wrapT", "REPEAT")),
                        t.optBoolean("mipmaps", true),
                        !"NEAREST".equalsIgnoreCase(t.optString("filter", "LINEAR")));
                def.textures.add(td);
            }
        }
        JSONArray layers = m.optJSONArray("layers");
        if (layers == null) layers = passes.optJSONArray("layers");  // extractor puts them in "passes"
        if (layers != null) {
            for (int i = 0; i < layers.length(); i++) {
                JSONObject l = layers.getJSONObject(i);
                LayerDef ld = new LayerDef();
                ld.name = l.optString("name", "layer" + i);
                ld.entry = l.isNull("entry") ? null : l.getString("entry");
                JSONArray size = l.optJSONArray("size");
                if (size != null && size.length() == 2) {
                    ld.fixedW = size.getInt(0);
                    ld.fixedH = size.getInt(1);
                }
                ld.scale = (float) l.optDouble("scale", 1.0);
                ld.format = l.optString("format", "RGBA16F");
                JSONObject every = l.optJSONObject("update");
                ld.interval = every != null ? Math.max(1, every.optInt("every", 1))
                        : parseInterval(l.optString("update", "always"));
                ld.persist = l.optBoolean("persist", false);
                // RGBA32F is not filterable on ES 3.0 without an extension: always NEAREST.
                ld.linear = !"NEAREST".equalsIgnoreCase(l.optString("filter", "LINEAR"))
                        && !"RGBA32F".equalsIgnoreCase(ld.format);
                ld.wrap = wrapMode(l.optString("wrap", "CLAMP_TO_EDGE"));
                ld.mipmaps = l.optBoolean("mipmaps", false);
                ld.unit = l.getInt("unit");
                ld.uniform = l.getString("uniform");
                def.layers.add(ld);
            }
        }
        JSONArray geometry = m.optJSONArray("geometry");
        if (geometry == null) geometry = passes.optJSONArray("draws");
        if (geometry != null) {
            for (int i = 0; i < geometry.length(); i++) {
                JSONObject g = geometry.getJSONObject(i);
                GeomDef gd = new GeomDef();
                gd.vs = g.getString("vs");
                gd.fs = g.getString("fs");
                gd.prim = primitive(g.optString("prim", "TRIANGLE_STRIP"));
                gd.verts = g.getInt("vertsPerInstance");
                gd.instances = g.optInt("instances", 1);
                gd.depthTest = "less".equalsIgnoreCase(g.optString("depth", "none"));
                gd.depthWrite = g.optBoolean("depthWrite", gd.depthTest);
                gd.blend = g.optString("blend", "none");
                gd.cull = g.optString("cull", "none");
                gd.target = g.isNull("target") ? null : g.optString("target", null);
                if ("fb".equals(gd.target)) {
                    gd.targetLayer = TARGET_FB;
                } else if (gd.target != null) {
                    for (int j = 0; j < def.layers.size(); j++) {
                        if (def.layers.get(j).name.equals(gd.target)) gd.targetLayer = j;
                    }
                    if (gd.targetLayer < 0) throw new JSONException("draw target " + gd.target + " is not a layer");
                    JSONArray extra = g.optJSONArray("extraTargets");
                    if (extra != null) {
                        gd.extraLayers = new int[extra.length()];
                        for (int k = 0; k < extra.length(); k++) {
                            gd.extraLayers[k] = -1;
                            for (int j = 0; j < def.layers.size(); j++) {
                                if (def.layers.get(j).name.equals(extra.getString(k))) gd.extraLayers[k] = j;
                            }
                            if (gd.extraLayers[k] < 0) {
                                throw new JSONException("draw target " + extra.getString(k) + " is not a layer");
                            }
                        }
                    }
                } else {
                    def.needsDepth |= gd.depthTest || gd.depthWrite;
                }
                def.geometry.add(gd);
            }
        }
        return def;
    }

    /** "once" = 0, "always" = 1, "every N" = N. */
    static int parseInterval(String update) {
        String u = update.trim().toLowerCase(Locale.US);
        if (u.equals("once")) return 0;
        if (u.startsWith("every")) {
            try {
                return Math.max(1, Integer.parseInt(u.substring(5).trim()));
            } catch (NumberFormatException e) {
                return 1;
            }
        }
        return 1;
    }

    static int wrapMode(String wrap) {
        if ("REPEAT".equalsIgnoreCase(wrap)) return GLES20.GL_REPEAT;
        if ("MIRRORED_REPEAT".equalsIgnoreCase(wrap)) return GLES20.GL_MIRRORED_REPEAT;
        return GLES20.GL_CLAMP_TO_EDGE;
    }

    static int primitive(String prim) {
        switch (prim.toUpperCase(Locale.US)) {
            case "TRIANGLES": return GLES20.GL_TRIANGLES;
            case "TRIANGLE_FAN": return GLES20.GL_TRIANGLE_FAN;
            case "POINTS": return GLES20.GL_POINTS;
            case "LINES": return GLES20.GL_LINES;
            case "LINE_STRIP": return GLES20.GL_LINE_STRIP;
            default: return GLES20.GL_TRIANGLE_STRIP;
        }
    }

    // ---------------------------------------------------------------------------------------
    // Any thread
    // ---------------------------------------------------------------------------------------

    /** Audio input for the styles: feed it beside projectM's waveform input. */
    public static nl.neerdael.projectm.core.audio.AudioFeatureTap audioTap() {
        return ModeLogicHost.tap();
    }

    public List<ModeInfo> modes() {
        return modeInfos;
    }

    /** Plays a style from the next frame on; null returns to projectM. */
    public void select(String modeId) {
        requested = modeId;
    }

    public String selectedModeId() {
        return requested;
    }

    public boolean hasFailed(String modeId) {
        return failed.contains(modeId);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** "WxH" of the last composite, for the STATS log line. */
    public String renderSizeLabel() {
        return renderSize;
    }

    public float audioLevel() {
        return audioLevel;
    }

    /** The style drawn by the last frame (GL thread view), or null. */
    public String activeModeId() {
        return active;
    }

    // ---------------------------------------------------------------------------------------
    // GL thread
    // ---------------------------------------------------------------------------------------

    /** A new GL context: every GL name from the old one is gone. */
    public void onSurfaceCreated() {
        programs.clear();
        postPrograms.clear();
        textures.onContextLost();
        vao = 0;
        fbTex[0] = fbTex[1] = fbFbo[0] = fbFbo[1] = 0;
        fbW = fbH = 0;
        compTex = compFbo = compW = compH = 0;
        bloomTex = bloomFbo = bloomW = bloomH = 0;
        layerStates = new LayerState[0];
        for (ModeDef d : defs.values()) {
            for (GeomDef g : d.geometry) {   // (names of the old context: forget, don't delete)
                g.mrtFbo = 0;
                g.mrtTex = new int[0];
            }
        }
        depthRb = depthW = depthH = depthAttachedTo = 0;
        hmTex = hmFbo = 0;
        contextReady = false;
        if (active != null) {
            active = null;  // re-activated (programs rebuilt) on the next frame
        }
    }

    private void initContext() {
        if (contextReady) return;
        contextReady = true;
        String ext = GLES20.glGetString(GLES20.GL_EXTENSIONS);
        halfFloat = ext != null && (ext.contains("GL_EXT_color_buffer_half_float")
                || ext.contains("GL_EXT_color_buffer_float"));
        internalFormat = halfFloat ? GL_RGBA16F : GLES30.GL_RGBA8;
        // The composite is written once per frame (no accumulation) and clamped to >= 0, so the
        // packed float format halves its bandwidth (render + mipmaps + bloom reads) at no visible cost.
        packedFloat = ext != null && ext.contains("GL_EXT_color_buffer_float");
        compFormat = packedFloat ? GLES30.GL_R11F_G11F_B10F : internalFormat;
        int[] units = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_IMAGE_UNITS, units, 0);
        maxUnits = Math.max(16, Math.min(units[0], 32));  // ES 3.0 guarantees 16
        bloomUnit = maxUnits - 1;  // modes use 0..13 (valley layers 11-13); keep bloom out of the way
        driverKey = GLES20.glGetString(GLES20.GL_RENDERER) + "|" + GLES20.glGetString(GLES20.GL_VERSION);
        programCache = new File(context.getCodeCacheDir(), "mode-programs");
        int[] name = new int[1];
        GLES30.glGenVertexArrays(1, name, 0);
        vao = name[0];
        Log.i(TAG, "Targets " + (halfFloat ? "RGBA16F" : "RGBA8") + ", " + units[0] + " texture units, bloom 1/" + bloomDiv);
    }

    /**
     * Draws one frame of the selected style to framebuffer 0 at {@code width}x{@code height}.
     * Returns false (drawing nothing) when no style is selected or it cannot be built.
     */
    public boolean drawFrame(int width, int height) {
        String want = requested;
        if (want == null || width <= 0 || height <= 0) {
            if (active != null) deactivate();
            return false;
        }
        if (failed.contains(want)) {
            if (active != null) deactivate();
            return false;
        }
        initContext();
        if (!want.equals(active) && !activate(want)) {
            failed.add(want);
            Listener l = listener;
            if (l != null) l.onModeFailed(want);
            if (active != null) deactivate();
            resetGlState();
            return false;
        }
        try {
            render(width, height);
        } catch (RuntimeException e) {
            Log.e(TAG, "Style " + active + " failed while drawing", e);
            failed.add(active);
            Listener l = listener;
            if (l != null) l.onModeFailed(active);
        }
        resetGlState();
        return true;
    }

    private boolean activate(String id) {
        ModeDef def = defs.get(id);
        if (def == null) {
            Log.w(TAG, "Unknown style " + id);
            return false;
        }
        if (!halfFloat && (def.heightMap || def.feedback)) {
            // Height maps are signed and above 1, feedback needs the headroom: RGBA8 would look wrong.
            Log.w(TAG, "Style " + id + " needs float render targets, unavailable on this GPU");
            return false;
        }
        long start = System.nanoTime();
        Programs p = programs.get(id);
        if (p == null) {
            p = buildPrograms(def);
            if (p == null) return false;
            programs.put(id, p);
        }
        Set<String> keep = new HashSet<>();
        for (TextureDef t : def.textures) keep.add(t.spec.asset);
        textures.retainOnly(keep);
        for (TextureDef t : def.textures) textures.request(t.spec);
        releaseComposite();  // its wrap mode differs between the two shader families
        releaseLayers();     // "once" layers re-render on every start
        havePrevFrame = false;
        if (!def.heightMap) releaseHeightMap();
        if (!def.feedback) releaseFeedback();
        active = id;
        activeDef = def;
        modeTime = 0;
        Float remembered = scaleByMode.get(id);
        internalScale = remembered == null ? 1f : remembered;
        scaleWindowStart = 0;
        goodWindows = 0;
        upFailures = 0;
        triedUp = false;
        lastFrameNanos = 0;
        uniforms.clear();
        logicHost.start(def.logic, id, def.renderScale);
        if (fbFbo[0] != 0) clearFeedback();
        setCaption("", 0f, true);
        Log.i(TAG, String.format(Locale.US, "Style %s ready in %.0f ms (%s)", id,
                (System.nanoTime() - start) / 1e6, def.logic));
        return true;
    }

    private Programs buildPrograms(ModeDef def) {
        try {
            String common = asset(DIR + def.common);
            String source = asset(DIR + def.source);
            Programs p = new Programs();
            if (def.christmas) {
                p.comp = GlProgram.build(def.info.id + "#render", common + source + wrappers.get("render"),
                        programCache, driverKey);
            } else {
                p.comp = GlProgram.build(def.info.id + "#comp", common + source + wrappers.get("comp"),
                        programCache, driverKey);
                if (def.feedback) {
                    p.fb = GlProgram.build(def.info.id + "#fb", common + source + wrappers.get("fb"),
                            programCache, driverKey);
                    if (p.fb == null) return null;
                }
                if (def.heightMap) {
                    p.hm = GlProgram.build(def.info.id + "#hm", common + source + wrappers.get("hm"),
                            programCache, driverKey);
                    if (p.hm == null) return null;
                }
            }
            if (p.comp == null) return null;
            p.layers = new GlProgram[def.layers.size()];
            for (int i = 0; i < p.layers.length; i++) {
                LayerDef l = def.layers.get(i);
                if (l.entry == null) continue;  // storage only
                p.layers[i] = GlProgram.build(def.info.id + "#layer:" + l.name,
                        common + source + "\nvoid main(){ o=" + l.entry + "(gl_FragCoord.xy); }", programCache, driverKey);
                if (p.layers[i] == null) return null;
            }
            p.geometry = new GlProgram[def.geometry.size()];
            String vertCommon = "#version 300 es\n#define VERT 1\n" + common.substring(common.indexOf('\n') + 1);
            for (int i = 0; i < p.geometry.length; i++) {
                GeomDef g = def.geometry.get(i);
                String vs = vertCommon + source + "\nvoid main(){ " + g.vs + "(gl_VertexID, gl_InstanceID); }";
                String fs = "#version 300 es\n#define GEOM_FS 1\n" + (g.extraLayers.length > 0 ? "#define MRT 1\n" : "")
                        + common.substring(common.indexOf('\n') + 1)
                        + source + "\nvoid main(){ o=" + g.fs + "(); }";
                p.geometry[i] = GlProgram.build(def.info.id + "#geom:" + g.vs + "/" + g.fs, vs, fs, programCache, driverKey);
                if (p.geometry[i] == null) return null;
            }
            String postKey = def.common + "+" + def.post;
            GlProgram post = postPrograms.get(postKey);
            GlProgram bloom = postPrograms.get(postKey + "#bloom");
            if (post == null) {
                String postSource = asset(DIR + def.post);
                String[] split = splitPost(postSource);
                if (split == null) {
                    // A post without the harness bloom sum (e.g. a retro style): one pass, as written.
                    Log.i(TAG, def.post + ": no bloom sum to split, single post pass");
                    post = GlProgram.build(def.post, common + postSource, programCache, driverKey);
                    if (post == null) return null;
                    postPrograms.put(postKey, post);
                } else {
                    bloom = GlProgram.build(def.post + "#bloom", common + split[0], programCache, driverKey);
                    post = GlProgram.build(def.post + "#final", common + split[1], programCache, driverKey);
                    if (post == null || bloom == null) return null;
                    postPrograms.put(postKey, post);
                    postPrograms.put(postKey + "#bloom", bloom);
                }
            }
            p.post = post;
            p.bloom = bloom;
            return p;
        } catch (IOException e) {
            Log.e(TAG, "Style " + def.info.id + ": missing shader asset " + e.getMessage());
            return null;
        }
    }

    /**
     * Splits the harness POST shader into (bloom sum at reduced size, final pass). The bloom sum
     * samples mip levels 1-7 (2 to 128 px wide), so computing it on a half-size grid and
     * upsampling bilinearly keeps the look while cutting ~35 taps per output pixel to one.
     */
    static String[] splitPost(String post) {
        int loopStart = post.indexOf("vec3 b=vec3(0.);");
        int loopEnd = post.indexOf("b/=wsum;");
        int main = post.indexOf("void main(){");
        if (loopStart < 0 || loopEnd < 0 || main < 0 || loopEnd < loopStart) return null;
        loopEnd += "b/=wsum;".length();
        String head = post.substring(0, loopStart);
        String bloomHead = head.replace("gl_FragCoord.xy/R", "(gl_FragCoord.xy*BS)/R");
        if (bloomHead.equals(head)) return null;
        String bloom = "uniform vec2 BS;   // output size / bloom target size\n"
                + bloomHead + post.substring(loopStart, loopEnd) + "\n  o=vec4(b,1.);\n}\n";
        String fin = "uniform sampler2D BL;   // bloom sum at reduced size (highest unit)\n"
                + head + "vec3 b=textureLod(BL,gl_FragCoord.xy/R,0.).rgb;" + post.substring(loopEnd);
        return new String[]{bloom, fin};
    }

    private void deactivate() {
        Log.i(TAG, "Back to projectM from " + active);
        active = null;
        activeDef = null;
        logicHost.stop();
        // Give projectM its memory back: targets and textures are rebuilt on the next style.
        releaseFeedback();
        releaseHeightMap();
        releaseComposite();
        releaseBloom();
        releaseLayers();
        releaseDepth();
        textures.release();
        setCaption("", 0f, true);
        renderSize = "-";
    }

    private void render(int width, int height) {
        ModeDef def = activeDef;
        Programs p = programs.get(active);
        long now = System.nanoTime();
        float dt = lastFrameNanos == 0 ? 1f / 60f : (now - lastFrameNanos) / 1e9f;
        lastFrameNanos = now;
        dt = Math.max(1f / 240f, Math.min(dt, 0.1f));
        modeTime += dt;
        float t = (float) (modeTime % TIME_WRAP);

        boolean prof = profiling;
        if (prof) { GLES20.glFinish(); mark(-1); }
        if (textures.pump()) {
            // A texture arrived: cached layers ("once" and "every N") baked without it are baked again
            // now, not up to N frames later (the snow globe's room stayed dark for ~3 s).
            for (int i = 0; i < layerStates.length && i < def.layers.size(); i++) {
                if (def.layers.get(i).interval != 1) layerStates[i].valid = false;
            }
        }
        long cpu0 = System.nanoTime();
        float renderScale = logicHost.update(modeTime, dt, uniforms, def.renderScale);
        if (prof) profAcc[5] += System.nanoTime() - cpu0;
        audioLevel = logicHost.audioLevel();
        if (def.label) setCaption(logicHost.captionText(), logicHost.captionAlpha(), false);
        renderScale = Math.max(0.1f, Math.min(1f, renderScale));

        ensureComposite(width, height);
        adaptScale(now);
        float inner = profiling ? 1f : internalScale;
        int fw = Math.max(1, Math.round(width * inner)), fh = Math.max(1, Math.round(height * inner));
        if (def.feedback) ensureFeedback(fw, fh);
        if (def.heightMap) ensureHeightMap();
        renderScale *= inner;
        int cw = Math.max(1, Math.round(width * renderScale));
        int ch = Math.max(1, Math.round(height * renderScale));
        if (def.needsDepth) ensureDepth(width, height);
        prepareLayers(def, t, cw, ch);  // also sets PT/PCA/LRESET for every program this frame

        GLES30.glBindVertexArray(vao);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        bindModeTextures(def);

        // 1. height map (R = full output size)
        if (def.heightMap && p.hm != null) {
            bindTarget(hmFbo, def.heightMapSize, def.heightMapSize, true);
            setCommon(p.hm, def, t, dt, width, height);
            draw();
        }

        if (prof) mark(0);
        // 2. feedback step: P = previous frame
        if (def.feedback && p.fb != null) {
            int src = current, dst = 1 - current;
            bindTarget(fbFbo[dst], fw, fh, true);
            bindTexture(0, fbTex[src]);
            setCommon(p.fb, def, t, dt, fw, fh);
            draw();
            // draws with "target": "fb" add to the new feedback frame (sprites leaving trails)
            for (int g = 0; g < def.geometry.size(); g++) {
                if (def.geometry.get(g).targetLayer == TARGET_FB) {
                    drawOne(def, def.geometry.get(g), p.geometry[g], t, dt, fw, fh);
                }
            }
            GLES30.glBindVertexArray(vao);
            current = dst;
        }

        if (prof) mark(1);
        // 2b. offscreen layers and the draws that target them (R = layer size)
        if (!def.layers.isEmpty()) renderLayers(def, p, t, dt, cw, ch);

        // 3. composite at the render scale: P = current feedback frame
        boolean full = cw == width && ch == height;
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, compFbo);
        if (!full && !def.christmas) {
            GLES20.glViewport(0, 0, width, height);
            invalidate();
            GLES20.glClearColor(0, 0, 0, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glViewport(0, 0, cw, ch);
        } else {
            if (full) invalidate();
            GLES20.glViewport(0, 0, cw, ch);
        }
        bindTexture(0, def.feedback ? fbTex[current] : 0);
        setCommon(p.comp, def, t, dt, cw, ch);
        if (profiling) step(null);
        draw();
        if (profiling) step("comp " + cw + "x" + ch);
        // 3b. geometry (meshes, sprites) into the composite, sharing a depth buffer
        if (!def.geometry.isEmpty()) drawGeometry(def, p, t, dt, cw, ch);
        if (prof) mark(2);
        bindTexture(0, compTex);
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
        if (prof) mark(3);

        // 4a. bloom sum at reduced size (P = mipmapped composite)
        if (p.bloom != null) {
            ensureBloom(width, height);
            bindTarget(bloomFbo, bloomW, bloomH, true);
            setCommon(p.bloom, def, t, dt, width, height);
            int rsb = p.bloom.loc("RS");
            if (rsb >= 0) GLES20.glUniform1f(rsb, renderScale);
            int scb = p.bloom.loc("SC");
            if (scb >= 0) GLES20.glUniform2f(scb, renderScale, renderScale);
            GLES20.glUniform2f(p.bloom.loc("BS"), (float) width / bloomW, (float) height / bloomH);
            draw();
        }
        if (prof) mark(3);

        // 4b. composite + bloom, tone map to the screen
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, width, height);
        invalidateDefault();
        bindTexture(bloomUnit, bloomTex);
        setCommon(p.post, def, t, dt, width, height);
        GLES20.glUniform1i(p.post.loc("BL"), bloomUnit);
        GLES20.glUniform1f(p.post.loc("BLOOM"), def.bloom);
        GLES20.glUniform1f(p.post.loc("EXPO"), def.expo);
        int rs = p.post.loc("RS");
        if (rs >= 0) GLES20.glUniform1f(rs, renderScale);
        int sc = p.post.loc("SC");
        if (sc >= 0) GLES20.glUniform2f(sc, renderScale, renderScale);
        draw();
        finishFrameState(t);
        renderSize = cw + "x" + ch + (def.feedback ? " fb=" + fw + "x" + fh : "");
        if (prof) {
            mark(4);
            profAcc[6] += System.nanoTime() - frameStartNanos;
            if (++profFrames >= 60) {
                Log.i(TAG, String.format(Locale.US, "PROFILE mode=%s out=%dx%d comp=%dx%d fb=%s hm=%s ms/frame: "
                                + "hm=%.2f fb=%.2f comp=%.2f mip=%.2f post=%.2f logicCpu=%.2f total=%.2f",
                        active, width, height, cw, ch, def.feedback ? fw + "x" + fh : "-",
                        def.heightMap ? def.heightMapSize + "^2" : "-",
                        profAcc[0] / 1e6 / profFrames, profAcc[1] / 1e6 / profFrames, profAcc[2] / 1e6 / profFrames,
                        profAcc[3] / 1e6 / profFrames, profAcc[4] / 1e6 / profFrames, profAcc[5] / 1e6 / profFrames,
                        profAcc[6] / 1e6 / profFrames));
                java.util.Arrays.fill(profAcc, 0);
                StringBuilder sb = new StringBuilder("PROFDETAIL mode=").append(active).append(" per frame over 60:");
                for (Map.Entry<String, long[]> e : profDetail.entrySet()) {
                    sb.append(String.format(Locale.US, " | %s: %.2f ms (%d runs)", e.getKey(),
                            e.getValue()[0] / 1e6 / 60, e.getValue()[1]));
                }
                Log.i(TAG, sb.toString());
                profDetail.clear();
                profFrames = 0;
            }
        }
    }

    // --- profiling (adb shell setprop debug.projectmtv.modeprofile 1): glFinish after each pass ---
    private volatile boolean profiling;
    private final long[] profAcc = new long[7];
    private int profFrames;
    private long markNanos;
    private long frameStartNanos;

    /** Turns per-pass GPU timing on or off (it stalls the pipeline; diagnostics only). */
    public void setProfiling(boolean enabled) {
        profiling = enabled;
    }

    private final Map<String, long[]> profDetail = new java.util.LinkedHashMap<>();
    private long stepNanos;

    /** Per-item GPU time (diagnostics): null starts a measurement, a label ends it. */
    private void step(String label) {
        GLES20.glFinish();
        long now = System.nanoTime();
        if (label != null) {
            long[] acc = profDetail.get(label);
            if (acc == null) profDetail.put(label, acc = new long[2]);
            acc[0] += now - stepNanos;
            acc[1]++;
        }
        stepNanos = now;
    }

    private static String drawLabel(GeomDef g) {
        return "draw " + g.vs + "/" + g.fs + (g.target != null ? "->" + g.target : "") + " "
                + g.verts + "x" + g.instances + " depth=" + (g.depthTest ? "less" : "none")
                + (g.depthWrite ? "+w" : "") + " blend=" + g.blend;
    }

    private void mark(int slot) {
        GLES20.glFinish();
        long now = System.nanoTime();
        if (slot < 0) frameStartNanos = now;
        else profAcc[slot] += now - markNanos;
        markNanos = now;
    }

    private void setCommon(GlProgram program, ModeDef def, float t, float dt, int w, int h) {
        program.use();
        uniforms.upload(program);
        GLES20.glUniform2f(program.loc("R"), w, h);
        GLES20.glUniform1f(program.loc("T"), t);
        int loc = program.loc("P");
        if (loc >= 0) GLES20.glUniform1i(loc, 0);
        if (!def.christmas && (loc = program.loc("HM")) >= 0) GLES20.glUniform1i(loc, 3);
        float[] xok = new float[4];
        boolean hasXok = false;
        for (TextureDef td : def.textures) {
            loc = program.loc(td.uniform);
            if (loc >= 0) GLES20.glUniform1i(loc, td.unit);
            if (td.okUniform == null) continue;
            float ok = textures.texture(td.spec.asset) != 0 ? 1f : 0f;
            if (td.okUniform.startsWith("XOK.")) {
                xok["xyzw".indexOf(td.okUniform.charAt(4))] = ok;
                hasXok = true;
            } else if ((loc = program.loc(td.okUniform)) >= 0) {
                GLES20.glUniform1f(loc, ok);
            }
        }
        if (hasXok && (loc = program.loc("XOK")) >= 0) GLES20.glUniform4f(loc, xok[0], xok[1], xok[2], xok[3]);
        for (LayerDef l : def.layers) {
            if ((loc = program.loc(l.uniform)) >= 0) GLES20.glUniform1i(loc, l.unit);
        }
    }

    private void bindModeTextures(ModeDef def) {
        for (TextureDef td : def.textures) bindTexture(td.unit, textures.texture(td.spec.asset));
        if (def.heightMap) bindTexture(3, hmTex);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }

    private static void bindTexture(int unit, int texture) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        if (unit != 0) GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }

    private void draw() {
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
    }

    private static void bindTarget(int fbo, int w, int h, boolean overwrite) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        GLES20.glViewport(0, 0, w, h);
        if (overwrite) invalidate();
    }

    /** Tile GPUs: the old contents need not be loaded before a full overwrite. */
    private static void invalidate() {
        GLES30.glInvalidateFramebuffer(GLES20.GL_FRAMEBUFFER, 1, new int[]{GLES20.GL_COLOR_ATTACHMENT0}, 0);
    }

    private static void invalidateDefault() {
        GLES30.glInvalidateFramebuffer(GLES20.GL_FRAMEBUFFER, 1, new int[]{GLES30.GL_COLOR}, 0);
    }

    // --- render targets ----------------------------------------------------------------------

    private int[] makeTarget(int w, int h, int levels, int wrap) {
        return makeTarget(w, h, levels, wrap, internalFormat, true);
    }

    private int[] makeTarget(int w, int h, int levels, int wrap, int format, boolean linear) {
        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0]);
        GLES30.glTexStorage2D(GLES20.GL_TEXTURE_2D, levels, format, w, h);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, linear
                ? (levels > 1 ? GLES20.GL_LINEAR_MIPMAP_LINEAR : GLES20.GL_LINEAR)
                : (levels > 1 ? GLES20.GL_NEAREST_MIPMAP_NEAREST : GLES20.GL_NEAREST));
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER,
                linear ? GLES20.GL_LINEAR : GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, wrap);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, wrap);
        int[] fbo = new int[1];
        GLES20.glGenFramebuffers(1, fbo, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, tex[0], 0);
        int status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            Log.w(TAG, "Render target incomplete (0x" + Integer.toHexString(status) + ")");
        }
        GLES20.glViewport(0, 0, w, h);
        GLES20.glClearColor(0, 0, 0, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        return new int[]{tex[0], fbo[0]};
    }

    private void ensureComposite(int w, int h) {
        if (compTex != 0 && compW == w && compH == h) return;
        releaseComposite();
        int levels = 1 + (int) Math.floor(Math.log(Math.max(w, h)) / Math.log(2));
        int[] t = makeTarget(w, h, levels, activeDef != null && activeDef.christmas
                ? GLES20.GL_CLAMP_TO_EDGE : GLES20.GL_MIRRORED_REPEAT, format(compFormatOverride, compFormat), true);
        compTex = t[0];
        compFbo = t[1];
        compW = w;
        compH = h;
    }

    private void ensureFeedback(int w, int h) {
        int fmt = format(fbFormatOverride != null ? fbFormatOverride : activeDef.fbFormat, internalFormat);
        if (fbTex[0] != 0 && fmt != fbFormatCur) releaseFeedback();
        fbFormatCur = fmt;
        if (fbTex[0] != 0 && fbW == w && fbH == h) return;
        int oldFbo = fbFbo[current], oldW = fbW, oldH = fbH;
        int[] oldTex = {fbTex[0], fbTex[1]}, oldFbos = {fbFbo[0], fbFbo[1]};
        for (int i = 0; i < 2; i++) {
            int[] t = makeTarget(w, h, 1, GLES20.GL_MIRRORED_REPEAT, fmt, true);
            fbTex[i] = t[0];
            fbFbo[i] = t[1];
        }
        if (oldTex[0] != 0) {
            // A new internal size keeps the trails: scale the last frame into the new buffer.
            GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, oldFbo);
            GLES20.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, fbFbo[0]);
            GLES30.glBlitFramebuffer(0, 0, oldW, oldH, 0, 0, w, h, GLES20.GL_COLOR_BUFFER_BIT, GLES20.GL_LINEAR);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glDeleteFramebuffers(2, oldFbos, 0);
            GLES20.glDeleteTextures(2, oldTex, 0);
        }
        fbW = w;
        fbH = h;
        current = 0;
    }

    // --- internal resolution: lowered (to a 0.5 floor) only while a style misses the target ---
    private static final float MIN_INTERNAL = 0.5f;  // user rule: 30 fps first, 720p preferred
    private static final float STEP = 0.875f;
    private final Map<String, Float> scaleByMode = java.util.Collections.synchronizedMap(new HashMap<String, Float>());
    private volatile float targetFps = 30f;
    private volatile float internalScale = 1f;
    private long scaleWindowStart;
    private long lastScaleFrame;
    private static final long PAUSE_GAP_NANOS = 500_000_000L;
    private int scaleFrames;
    private int goodWindows;
    private int upFailures;
    private boolean triedUp;

    /** Whether the active style already renders at the lowest internal scale (any thread). */
    public boolean atMinimumInternalScale() {
        return internalScale <= MIN_INTERNAL + 1e-3f;
    }

    /** Seeds a style's starting internal scale (e.g. remembered from an earlier session). */
    public void rememberScale(String modeId, float scale) {
        if (modeId != null && scale >= MIN_INTERNAL && scale <= 1f) scaleByMode.put(modeId, scale);
    }

    /** The active style's current internal scale (any thread). */
    public float internalScale() {
        return internalScale;
    }

    /** Whether the active style renders at its full internal scale (any thread). */
    public boolean atFullInternalScale() {
        return internalScale >= 0.999f;
    }

        /** The frame rate the view paces to (UI thread). */
    public void setTargetFps(float fps) {
        if (fps > 0) targetFps = fps;
    }

    private void adaptScale(long now) {
        if (profiling) return;
        // A frame gap over 0.5 s is a pause (onPause/onResume with the EGL context kept), not slow
        // rendering: a window spanning it would read ~0 fps and lower the (saved) scale each time.
        if (lastScaleFrame != 0 && now - lastScaleFrame > PAUSE_GAP_NANOS) scaleWindowStart = 0;
        lastScaleFrame = now;
        if (scaleWindowStart == 0) {
            // The first 2 s of a style (program setup, cache/layer rebuilds, first textures) are not its
            // steady frame rate: start measuring after them, so a start-up hitch never lowers the scale.
            scaleWindowStart = now + 2_000_000_000L;
            scaleFrames = 0;
            return;
        }
        if (now < scaleWindowStart) return;
        scaleFrames++;
        if (now - scaleWindowStart < 2_000_000_000L) return;
        float fps = scaleFrames * 1e9f / (now - scaleWindowStart);
        scaleWindowStart = now;
        scaleFrames = 0;
        float before = internalScale;
        if (fps < targetFps * 0.97f) {
            goodWindows = 0;
            if (triedUp) upFailures++;
            internalScale = Math.max(MIN_INTERNAL, internalScale * STEP);
        } else if (fps >= targetFps * 0.985f && internalScale < 1f) {
            if (++goodWindows >= 3 << Math.min(upFailures, 4)) {
                goodWindows = 0;
                internalScale = Math.min(1f, internalScale / STEP);
                triedUp = true;
                scaleByMode.put(active, internalScale);
                return;
            }
        }
        triedUp = false;
        if (internalScale != before) {
            scaleByMode.put(active, internalScale);
            Log.i(TAG, String.format(Locale.US, "Style %s internal scale %.2f (%.1f fps)", active, internalScale, fps));
        }
    }

    private void clearFeedback() {
        for (int fbo : fbFbo) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
            GLES20.glClearColor(0, 0, 0, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        }
    }

    private void ensureHeightMap() {
        if (hmTex != 0) return;
        int[] t = makeTarget(HM_TEXTURE, HM_TEXTURE, 1, GLES20.GL_CLAMP_TO_EDGE);
        hmTex = t[0];
        hmFbo = t[1];
    }

    // --- layers ------------------------------------------------------------------------------

    private static final class LayerState {
        int tex, fbo, w, h;
        boolean valid;
        int frames;
    }

    private LayerState[] layerStates = new LayerState[0];

    /**
     * Layer phase: for each layer in manifest order, its full-screen pass (unless it is storage
     * only, "entry": null) followed by the draws that target it ("target": layer name, in geometry
     * list order). PT, PCA and LRESET are mode-wide: the previous frame's T and CA, and 1 when any
     * layer was (re)created or T jumped.
     */
    private void renderLayers(ModeDef def, Programs p, float t, float dt, int cw, int ch) {
        boolean[] drawn = new boolean[layerStates.length];
        // 1. the layers' own passes, in manifest order
        for (int i = 0; i < layerStates.length; i++) {
            LayerDef l = def.layers.get(i);
            LayerState st = layerStates[i];
            boolean due = !st.valid || frameReset || l.interval == 1
                    || (l.interval > 1 && st.frames % l.interval == 0);
            st.frames++;
            if (l.entry != null && due) {
                bindTexture(l.unit, 0);  // never sample the target being drawn
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, st.fbo);
                GLES20.glViewport(0, 0, st.w, st.h);
                if (!l.persist || !st.valid) invalidate();
                setCommon(p.layers[i], def, t, dt, st.w, st.h);
                if (profiling) step(null);
                draw();
                if (profiling) step("layer " + l.name + " " + st.w + "x" + st.h);
                drawn[i] = true;
            }
            st.valid = true;
            bindTexture(l.unit, st.tex);
        }
        // 2. draws into layers, in the draw list's order (later ones may sample earlier results)
        for (int g = 0; g < def.geometry.size(); g++) {
            int i = def.geometry.get(g).targetLayer;
            if (i < 0) continue;
            LayerState st = layerStates[i];
            GeomDef gd = def.geometry.get(g);
            int unit = def.layers.get(i).unit;
            bindTexture(unit, 0);
            for (int e : gd.extraLayers) bindTexture(def.layers.get(e).unit, 0);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,
                    gd.extraLayers.length > 0 ? mrtFramebuffer(gd, i) : st.fbo);
            GLES20.glViewport(0, 0, st.w, st.h);
            if (profiling) step(null);
            drawOne(def, gd, p.geometry[g], t, dt, st.w, st.h);
            if (profiling) step(drawLabel(gd));
            bindTexture(unit, st.tex);
            drawn[i] = true;
            for (int e : gd.extraLayers) {
                bindTexture(def.layers.get(e).unit, layerStates[e].tex);
                drawn[e] = true;
            }
        }
        for (int i = 0; i < layerStates.length; i++) {
            if (!drawn[i] || !def.layers.get(i).mipmaps) continue;
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + def.layers.get(i).unit);
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        }
        GLES30.glBindVertexArray(vao);
    }

    private boolean frameReset;
    private boolean havePrevFrame;
    private float prevT;
    private final float[] prevCA = new float[4];

    /** Creates/resizes layer targets and sets PT, PCA, LRESET for every program of this frame. */
    private void prepareLayers(ModeDef def, float t, int cw, int ch) {
        boolean reset = !havePrevFrame || t < prevT || t - prevT > 0.5f;
        if (layerStates.length != def.layers.size()) {
            releaseLayers();
            layerStates = new LayerState[def.layers.size()];
            for (int i = 0; i < layerStates.length; i++) layerStates[i] = new LayerState();
        }
        for (int i = 0; i < layerStates.length; i++) {
            LayerDef l = def.layers.get(i);
            LayerState st = layerStates[i];
            int w = l.fixedW > 0 ? l.fixedW : Math.max(1, Math.round(cw * l.scale));
            int h = l.fixedH > 0 ? l.fixedH : Math.max(1, Math.round(ch * l.scale));
            if (st.tex != 0 && st.w == w && st.h == h) continue;
            deleteLayer(st);
            int levels = l.mipmaps ? 1 + (int) Math.floor(Math.log(Math.max(w, h)) / Math.log(2)) : 1;
            int[] tf = makeTarget(w, h, levels, l.wrap, layerFormat(l.format),
                    l.linear);
            st.tex = tf[0];
            st.fbo = tf[1];
            st.w = w;
            st.h = h;
            // Storage layers start at 0 (makeTarget cleared to opaque black).
            GLES20.glClearColor(0, 0, 0, 0);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glClearColor(0, 0, 0, 1);
            st.valid = false;
            reset = true;
        }
        frameReset = reset;
        if (reset) {
            // Contents are invalid: shaders rebuild from scratch, with PT = T and PCA = CA.
            uniforms.set("PT", t);
            float[] ca = new float[4];
            uniforms.get4("CA", ca);
            uniforms.set("PCA", ca[0], ca[1], ca[2], ca[3]);
        } else {
            uniforms.set("PT", prevT);
            uniforms.set("PCA", prevCA[0], prevCA[1], prevCA[2], prevCA[3]);
        }
        uniforms.set("LRESET", reset ? 1f : 0f);
    }

    private void finishFrameState(float t) {
        havePrevFrame = true;
        prevT = t;
        uniforms.get4("CA", prevCA);
    }

    private void deleteLayer(LayerState st) {
        if (st.tex != 0) {
            GLES20.glDeleteFramebuffers(1, new int[]{st.fbo}, 0);
            GLES20.glDeleteTextures(1, new int[]{st.tex}, 0);
        }
        st.tex = st.fbo = st.w = st.h = 0;
        st.valid = false;
        st.frames = 0;
    }

    private void releaseLayers() {
        for (LayerState st : layerStates) deleteLayer(st);
        layerStates = new LayerState[0];
        for (ModeDef d : defs.values()) {
            for (GeomDef g : d.geometry) releaseMrt(g);
        }
    }

    /** The draw's multiple-render-target framebuffer (target + extraTargets), rebuilt when a layer was recreated. */
    private int mrtFramebuffer(GeomDef g, int target) {
        int n = 1 + g.extraLayers.length;
        int[] tex = new int[n];
        tex[0] = layerStates[target].tex;
        for (int k = 1; k < n; k++) tex[k] = layerStates[g.extraLayers[k - 1]].tex;
        if (g.mrtFbo != 0 && java.util.Arrays.equals(tex, g.mrtTex)) return g.mrtFbo;
        releaseMrt(g);
        int[] fb = new int[1];
        GLES20.glGenFramebuffers(1, fb, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb[0]);
        int[] bufs = new int[n];
        for (int k = 0; k < n; k++) {
            bufs[k] = GLES30.GL_COLOR_ATTACHMENT0 + k;
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, bufs[k], GLES20.GL_TEXTURE_2D, tex[k], 0);
        }
        GLES30.glDrawBuffers(n, bufs, 0);
        int status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) Log.w(TAG, "MRT framebuffer incomplete: " + status);
        g.mrtFbo = fb[0];
        g.mrtTex = tex;
        return g.mrtFbo;
    }

    private static void releaseMrt(GeomDef g) {
        if (g.mrtFbo != 0) GLES20.glDeleteFramebuffers(1, new int[]{g.mrtFbo}, 0);
        g.mrtFbo = 0;
        g.mrtTex = new int[0];
    }

    // --- geometry ----------------------------------------------------------------------------

    private int depthRb, depthW, depthH, depthAttachedTo;

    private void ensureDepth(int w, int h) {
        if (depthRb == 0 || depthW != w || depthH != h) {
            releaseDepth();
            int[] rb = new int[1];
            GLES20.glGenRenderbuffers(1, rb, 0);
            GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, rb[0]);
            GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT24, w, h);
            GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, 0);
            depthRb = rb[0];
            depthW = w;
            depthH = h;
        }
        if (depthAttachedTo != compFbo) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, compFbo);
            GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT,
                    GLES20.GL_RENDERBUFFER, depthRb);
            depthAttachedTo = compFbo;
        }
    }

    private void releaseDepth() {
        if (depthRb != 0) GLES20.glDeleteRenderbuffers(1, new int[]{depthRb}, 0);
        depthRb = depthW = depthH = depthAttachedTo = 0;
    }

    private static final int[] DEPTH_ATTACHMENT = {GLES20.GL_DEPTH_ATTACHMENT};

    private void drawGeometry(ModeDef def, Programs p, float t, float dt, int cw, int ch) {
        if (def.needsDepth) {
            GLES20.glDepthMask(true);
            GLES20.glClearDepthf(1f);
            GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT);
        }
        for (int i = 0; i < p.geometry.length; i++) {
            GeomDef g = def.geometry.get(i);
            if (g.targetLayer != -1) continue;
            if (profiling) step(null);
            drawOne(def, g, p.geometry[i], t, dt, cw, ch);
            if (profiling) step(drawLabel(g));
        }
        if (def.needsDepth) {
            // The depth values are not needed after this pass (tile GPUs skip writing them back).
            GLES30.glInvalidateFramebuffer(GLES20.GL_FRAMEBUFFER, 1, DEPTH_ATTACHMENT, 0);
        }
    }

    /** One instanced, attribute-less draw into the bound target; leaves blend/depth/cull off. */
    private void drawOne(ModeDef def, GeomDef g, GlProgram prog, float t, float dt, int w, int h) {
        boolean onComposite = g.targetLayer == -1;  // only the composite has depth
        boolean write = onComposite && g.depthWrite;
        if (onComposite && (g.depthTest || write)) {
            // Depth writes need the test enabled; "none" with depthWrite writes unconditionally.
            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
            GLES20.glDepthFunc(g.depthTest ? GLES20.GL_LESS : GLES20.GL_ALWAYS);
        } else {
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        }
        GLES20.glDepthMask(write);
        if ("add".equalsIgnoreCase(g.blend)) {
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE);
        } else if ("premul".equalsIgnoreCase(g.blend)) {
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        } else {
            GLES20.glDisable(GLES20.GL_BLEND);
        }
        if ("back".equalsIgnoreCase(g.cull) || "front".equalsIgnoreCase(g.cull)) {
            GLES20.glEnable(GLES20.GL_CULL_FACE);
            GLES20.glCullFace("back".equalsIgnoreCase(g.cull) ? GLES20.GL_BACK : GLES20.GL_FRONT);
        } else {
            GLES20.glDisable(GLES20.GL_CULL_FACE);
        }
        setCommon(prog, def, t, dt, w, h);
        GLES30.glDrawArraysInstanced(g.prim, 0, g.verts, Math.max(1, g.instances));
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        GLES20.glDepthMask(true);
    }

    private int bloomTex, bloomFbo, bloomW, bloomH;

    private void ensureBloom(int w, int h) {
        int div = bloomDiv;
        int bw = Math.max(1, (w + div - 1) / div), bh = Math.max(1, (h + div - 1) / div);
        if (bloomTex != 0 && bloomW == bw && bloomH == bh) return;
        releaseBloom();
        int[] t = makeTarget(bw, bh, 1, GLES20.GL_CLAMP_TO_EDGE);
        bloomTex = t[0];
        bloomFbo = t[1];
        bloomW = bw;
        bloomH = bh;
    }

    private void releaseBloom() {
        if (bloomTex != 0) {
            GLES20.glDeleteFramebuffers(1, new int[]{bloomFbo}, 0);
            GLES20.glDeleteTextures(1, new int[]{bloomTex}, 0);
        }
        bloomTex = bloomFbo = bloomW = bloomH = 0;
    }

    private void releaseComposite() {
        if (compTex != 0) {
            GLES20.glDeleteFramebuffers(1, new int[]{compFbo}, 0);
            GLES20.glDeleteTextures(1, new int[]{compTex}, 0);
        }
        compTex = compFbo = compW = compH = 0;
        depthAttachedTo = 0;
    }

    private void releaseFeedback() {
        if (fbTex[0] != 0) {
            GLES20.glDeleteFramebuffers(2, fbFbo, 0);
            GLES20.glDeleteTextures(2, fbTex, 0);
        }
        fbTex[0] = fbTex[1] = fbFbo[0] = fbFbo[1] = 0;
        fbW = fbH = 0;
    }

    private void releaseHeightMap() {
        if (hmTex != 0) {
            GLES20.glDeleteFramebuffers(1, new int[]{hmFbo}, 0);
            GLES20.glDeleteTextures(1, new int[]{hmTex}, 0);
        }
        hmTex = hmFbo = 0;
    }

    /** Leaves the GL state projectM expects after one of our frames. */
    private void resetGlState() {
        GLES20.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0);
        GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0);
        GLES20.glUseProgram(0);
        GLES30.glBindVertexArray(0);
        for (int unit = Math.max(maxUnits, 12) - 1; unit >= 0; unit--) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
    }

    /** GL thread: frees everything (the renderer is shutting down). */
    public void release() {
        if (active != null) deactivate();
        for (Programs p : programs.values()) {
            if (p.fb != null) p.fb.release();
            if (p.comp != null) p.comp.release();
            if (p.hm != null) p.hm.release();
        }
        for (GlProgram post : postPrograms.values()) post.release();
        programs.clear();
        postPrograms.clear();
        if (vao != 0) GLES30.glDeleteVertexArrays(1, new int[]{vao}, 0);
        vao = 0;
        contextReady = false;
    }

    private void setCaption(String text, float alpha, boolean force) {
        if (text == null) text = "";
        long now = System.nanoTime();
        boolean changed = !text.equals(lastCaption) || Math.abs(alpha - lastCaptionAlpha) > 0.03f;
        if (!force && (!changed || now - lastCaptionNanos < 66_000_000L)) return;
        lastCaption = text;
        lastCaptionAlpha = alpha;
        lastCaptionNanos = now;
        Listener l = listener;
        if (l != null) l.onCaption(text, alpha);
    }

    // --- assets ------------------------------------------------------------------------------

    private String asset(String path) throws IOException {
        String cached = sourceCache.get(path);
        if (cached != null) return cached;
        String text = readAsset(path);
        sourceCache.put(path, text);
        return text;
    }

    private String readAsset(String path) throws IOException {
        if (devDir != null && path.startsWith(DIR)) {
            File f = new File(devDir, path.substring(DIR.length()));
            if (f.isFile()) {
                try (InputStream in = new java.io.FileInputStream(f)) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    return out.toString("UTF-8");
                }
            }
        }
        try (InputStream in = assets.open(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }
}
