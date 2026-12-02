package nl.neerdael.projectm.core.modes.logic;

/** Creates the logic named by a modes.json "logic" field. */
public final class ModeLogics {
  private ModeLogics() {}

  /**
   * @param logic       manifest class name (DefaultLogic, ValleyLogic, StarSwirlLogic, ChristmasLogic, FireLogic)
   * @param renderScale manifest renderScale.default
   */
  public static ModeLogic create(String logic, float renderScale) {
    if ("ValleyLogic".equals(logic)) return new ValleyLogic(renderScale);
    if ("StarSwirlLogic".equals(logic)) return new StarSwirlLogic(renderScale);
    if ("ChristmasLogic".equals(logic)) return new ChristmasLogic(renderScale);
    if ("FireLogic".equals(logic)) return new FireLogic(renderScale);
    return new DefaultLogic(renderScale);
  }
}
