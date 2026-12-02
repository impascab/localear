package nl.neerdael.projectm.core.modes.logic;

/**
 * Per-mode CPU logic of the clean-room visualizer modes (see app/src/main/assets/modes/modes.json,
 * field "logic"). Ports the JavaScript that drives the uniforms in docs/cleanroom/preview/index.html and
 * docs/cleanroom/christmas/indoor/src/template.html. Implementations keep only transient state derived
 * from the mode start; nothing is persisted.
 */
public interface ModeLogic {
  /** called once per frame on the GL thread; modeTime = seconds since the mode started (monotonic), dt = frame delta seconds */
  void update(double modeTime, double dt, nl.neerdael.projectm.core.audio.AudioFeatures a, UniformSink u);

  interface UniformSink {
    void set1f(String n, float x);
    void set2f(String n, float x, float y);
    void set3f(String n, float x, float y, float z);
    void set4f(String n, float x, float y, float z, float w);
    void label(String text, float alpha);
    void renderScale(float s);
  }
}
