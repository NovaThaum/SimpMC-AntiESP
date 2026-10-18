package cn.simpmc.antiesp.core;

/** The per-observer view envelope is horizontal; entity tracking can impose a smaller range. */
public record ViewRange(int chunks) {
  public static ViewRange effective(int server, int send, int client) {
    int result = Math.max(2, server);
    if (send > 0) result = Math.min(result, send);
    if (client > 0) result = Math.min(result, Math.max(2, client));
    return new ViewRange(result);
  }

  public boolean contains(double observerX, double observerZ, double targetX, double targetZ) {
    double dx = targetX - observerX, dz = targetZ - observerZ;
    double radius = chunks * 16.0;
    return dx * dx + dz * dz <= radius * radius;
  }
}
