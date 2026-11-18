package cn.simpmc.antiesp.legacy;

/** Grid traversal. Unknown/unloaded cells must be reported as opaque by the caller. */
public final class VoxelRay {
  private VoxelRay() {}

  @FunctionalInterface
  public interface Occlusion {
    boolean opaque(int x, int y, int z);
  }

  public static boolean clear(
      double sx,
      double sy,
      double sz,
      double ex,
      double ey,
      double ez,
      boolean ignoreTarget,
      Occlusion grid) {
    if (!Double.isFinite(sx + sy + sz + ex + ey + ez)) return false;
    int x = floor(sx), y = floor(sy), z = floor(sz);
    int tx = floor(ex), ty = floor(ey), tz = floor(ez);
    double dx = ex - sx, dy = ey - sy, dz = ez - sz;
    int stepx = Double.compare(dx, 0), stepy = Double.compare(dy, 0), stepz = Double.compare(dz, 0);
    double ax = boundary(sx, dx), ay = boundary(sy, dy), az = boundary(sz, dz);
    double ix = dx == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dx);
    double iy = dy == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dy);
    double iz = dz == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dz);
    // The eye cell is deliberately skipped (e.g. water, spectator camera, clipped eye).
    for (int steps = 0; steps < 2048; steps++) {
      if (x == tx && y == ty && z == tz) return true;
      double next = Math.min(ax, Math.min(ay, az));
      // Advance all tied axes: merely touching a corner must not falsely occlude a ray.
      if (ax <= next + 1e-12) {
        x += stepx;
        ax += ix;
      }
      if (ay <= next + 1e-12) {
        y += stepy;
        ay += iy;
      }
      if (az <= next + 1e-12) {
        z += stepz;
        az += iz;
      }
      if (ignoreTarget && x == tx && y == ty && z == tz) return true;
      if (grid.opaque(x, y, z)) return false;
    }
    return false;
  }

  private static int floor(double n) {
    return (int) Math.floor(n);
  }

  private static double boundary(double n, double delta) {
    if (delta > 0) return (Math.floor(n) + 1 - n) / delta;
    if (delta < 0) return (n - Math.floor(n)) / -delta;
    return Double.POSITIVE_INFINITY;
  }
}
