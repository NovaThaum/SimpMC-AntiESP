package cn.simpmc.antiesp;

import cn.simpmc.antiesp.core.BlockPos;
import cn.simpmc.antiesp.core.ViewRange;
import cn.simpmc.antiesp.core.VoxelRay;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;

/** Main-thread only. Tick-local cache never loads chunks or survives a world change. */
final class Visibility {
  private World world;
  private Location eye;
  private final Map<BlockPos, Boolean> opaque = new HashMap<>();
  private final VoxelRay.Occlusion grid;
  private ViewRange range;

  Visibility(Player player) {
    world = player.getWorld();
    eye = player.getEyeLocation();
    grid = this::opaque;
    range =
        ViewRange.effective(
            player.getViewDistance(), player.getSendViewDistance(), player.getClientViewDistance());
  }

  Visibility(World world, Location eye, VoxelRay.Occlusion grid) {
    this.world = world;
    this.eye = eye;
    this.grid = grid;
    range = new ViewRange(32);
  }

  /** Worker-only visibility; all geometry comes from the connection terrain and observation. */
  Visibility(Observation frame, ChunkPrivacy terrain) {
    world = null;
    eye = new Location(null, frame.x(), frame.y(), frame.z());
    grid = terrain::opaque;
    range = new ViewRange(frame.range());
  }

  boolean entity(Observation.Target b) {
    if (!range.contains(eyeX(), eyeZ(), (b.minX() + b.maxX()) / 2, (b.minZ() + b.maxZ()) / 2))
      return false;
    for (int xi = 0; xi < 3; xi++)
      for (int yi = 0; yi < 5; yi++)
        for (int zi = 0; zi < 3; zi++) {
          double x = b.minX() + .001 + Math.max(0, b.maxX() - b.minX() - .002) * xi / 2;
          double y = b.minY() + .001 + Math.max(0, b.maxY() - b.minY() - .002) * yi / 4;
          double z = b.minZ() + .001 + Math.max(0, b.maxZ() - b.minZ() - .002) * zi / 2;
          if (ray(x, y, z, false)) return true;
        }
    return false;
  }

  /** Refreshes camera-dependent state before the block phase sees current world changes. */
  void refresh(Player player) {
    opaque.clear();
    world = player.getWorld();
    eye = player.getEyeLocation();
    range =
        ViewRange.effective(
            player.getViewDistance(), player.getSendViewDistance(), player.getClientViewDistance());
  }

  int viewChunks() {
    return range.chunks();
  }

  double eyeX() {
    return eye.getX();
  }

  double eyeY() {
    return eye.getY();
  }

  double eyeZ() {
    return eye.getZ();
  }

  boolean inRange(Entity target) {
    if (target.getWorld() != world) return false;
    Location location = target.getLocation();
    return range.contains(eye.getX(), eye.getZ(), location.getX(), location.getZ());
  }

  boolean player(Player target) {
    return entity(target);
  }

  boolean entity(Entity target) {
    if (!inRange(target)) return false;
    BoundingBox actual = target.getBoundingBox();
    double cx = actual.getCenterX(), cy = actual.getCenterY(), cz = actual.getCenterZ();
    if (ray(cx, cy, cz, false)) return true;
    // Stay inside real bounds; expansion can reveal a player before their body clears a corner.
    double minX = actual.getMinX() + .001;
    double minY = actual.getMinY() + .001;
    double minZ = actual.getMinZ() + .001;
    double maxX = actual.getMaxX() - .001;
    double maxY = actual.getMaxY() - .001;
    double maxZ = actual.getMaxZ() - .001;
    double height = actual.getHeight();
    for (int xi = 0; xi < 3; xi++) {
      double x = xi == 0 ? minX : xi == 1 ? cx : maxX;
      for (int yi = 0; yi < 5; yi++) {
        double y =
            switch (yi) {
              case 0 -> minY;
              case 1 -> actual.getMinY() + height * .25;
              case 2 -> actual.getCenterY();
              case 3 -> actual.getMinY() + height * .75;
              default -> maxY;
            };
        for (int zi = 0; zi < 3; zi++) {
          double z = zi == 0 ? minZ : zi == 1 ? cz : maxZ;
          if (ray(x, y, z, false)) return true;
        }
      }
    }
    return false;
  }

  boolean block(BlockPos p) {
    if (!range.contains(eye.getX(), eye.getZ(), p.x() + .5, p.z() + .5)) return false;
    double cx = p.x() + .5, cy = p.y() + .5, cz = p.z() + .5;
    if (ray(cx, cy, cz, true)) return true;
    // Check face corners inside the target cell, not just the centre of a visible surface.
    double minX = p.x() + .02, maxX = p.x() + .98;
    double minY = p.y() + .02, maxY = p.y() + .98;
    double minZ = p.z() + .02, maxZ = p.z() + .98;
    for (int xi = 0; xi < 2; xi++) {
      double x = xi == 0 ? minX : maxX;
      for (int yi = 0; yi < 2; yi++) {
        double y = yi == 0 ? minY : maxY;
        for (int zi = 0; zi < 2; zi++) {
          double z = zi == 0 ? minZ : maxZ;
          if (ray(x, y, z, true)) return true;
        }
      }
    }
    return false;
  }

  private boolean ray(double x, double y, double z, boolean block) {
    return VoxelRay.clear(eye.getX(), eye.getY(), eye.getZ(), x, y, z, block, grid);
  }

  private boolean opaque(int x, int y, int z) {
    if (y < world.getMinHeight() || y >= world.getMaxHeight()) return false;
    return opaque.computeIfAbsent(
        new BlockPos(x, y, z),
        p ->
            !world.isChunkLoaded(x >> 4, z >> 4)
                || world.getBlockAt(x, y, z).getType().isOccluding());
  }
}
