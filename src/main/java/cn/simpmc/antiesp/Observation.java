package cn.simpmc.antiesp;

import cn.simpmc.antiesp.core.*;
import java.util.*;
import org.bukkit.ChunkSnapshot;

/** Immutable main-thread capture. Workers never dereference live world or entity handles. */
record Observation(
    UUID world,
    UUID self,
    double x,
    double y,
    double z,
    int range,
    int minY,
    int maxY,
    int ceiling,
    boolean bypass,
    long tick,
    Map<Long, ChunkSnapshot> chunks,
    Map<Integer, Target> targets) {
  record Target(
      int id,
      UUID uuid,
      double minX,
      double minY,
      double minZ,
      double maxX,
      double maxY,
      double maxZ,
      boolean forcedHidden) {}

  boolean opaque(int bx, int by, int bz) {
    if (by < minY || by >= maxY) return false;
    ChunkSnapshot chunk = chunks.get(BlockPos.chunkKey(bx >> 4, bz >> 4));
    return chunk == null
        || ChunkPrivacy.snapshotOccluding(chunk.getBlockType(bx & 15, by, bz & 15));
  }
}
