package cn.simpmc.antiesp;

import cn.simpmc.antiesp.core.BlockPos;
import cn.simpmc.antiesp.core.VoxelRay;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.chunk.*;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.*;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntPredicate;
import org.bukkit.Material;

/** Per-connection terrain owned by the serial worker; no live world API here. */
final class ChunkPrivacy {
  private static final ClientVersion VERSION = ClientVersion.V_1_21_11;
  private static final Map<Integer, Boolean> OPAQUE = new ConcurrentHashMap<>();
  private static Map<String, Boolean> materials = Map.of();
  private static Map<Material, Boolean> snapshotOpacity = Map.of();

  static boolean snapshotOccluding(Material material) {
    return snapshotOpacity.getOrDefault(material, true);
  }

  private final IntPredicate occlusion;
  private final LinkedHashMap<Long, Terrain> chunks = new LinkedHashMap<>();
  Observation source;
  private Observation lineSource;
  private final Map<Long, Boolean> knownColumns = new HashMap<>();
  private int ceiling = Integer.MIN_VALUE;
  private double eyeX = Double.NaN, eyeY, eyeZ;
  private int viewChunks = 2;
  private long lastKey;
  private Terrain lastTerrain;

  ChunkPrivacy() {
    this(ChunkPrivacy::occluding);
  }

  ChunkPrivacy(IntPredicate occlusion) {
    this.occlusion = occlusion;
  }

  /** Resolve Paper registries on the main thread before any packet callbacks. */
  static void initializeOpacity() {
    Map<String, Boolean> values = new HashMap<>();
    Map<Material, Boolean> captured = new EnumMap<>(Material.class);
    for (Material material : Material.values())
      if (material.isBlock()) {
        boolean opaque = material.isOccluding();
        values.put(material.getKey().getKey(), opaque);
        captured.put(material, opaque);
      }
    materials = Map.copyOf(values);
    snapshotOpacity = Map.copyOf(captured);
    OPAQUE.clear();
  }

  private static boolean occluding(int id) {
    return OPAQUE.computeIfAbsent(
        id,
        value ->
            materials.getOrDefault(
                WrappedBlockState.getByGlobalId(VERSION, value, false).getType().getName(), true));
  }

  void camera(double x, double y, double z, int range) {
    if (eyeX == x && eyeY == y && eyeZ == z && viewChunks == range) return;
    knownColumns.clear();
    eyeX = x;
    eyeY = y;
    eyeZ = z;
    viewChunks = range;
  }

  void clear() {
    chunks.clear();
    knownColumns.clear();
    lastTerrain = null;
    eyeX = Double.NaN;
    ceiling = Integer.MIN_VALUE;
  }

  void unload(long key) {
    chunks.remove(key);
    knownColumns.clear();
    lastTerrain = null;
  }

  int size() {
    return chunks.size();
  }

  boolean contains(long key) {
    return chunks.containsKey(key);
  }

  boolean visible(BlockPos pos) {
    if (!Double.isFinite(eyeX) || enclosed(pos)) return false;
    if (ray(pos.x() + .5, pos.y() + .5, pos.z() + .5)) return true;
    for (int dx = 0; dx < 2; dx++)
      for (int dy = 0; dy < 2; dy++)
        for (int dz = 0; dz < 2; dz++)
          if (ray(
              pos.x() + (dx == 0 ? .02 : .98),
              pos.y() + (dy == 0 ? .02 : .98),
              pos.z() + (dz == 0 ? .02 : .98))) return true;
    return false;
  }

  private boolean ray(double x, double y, double z) {
    double sx = eyeX, sy = eyeY, sz = eyeZ;
    if (source != null && knownRectangle(x, z)) {
      double top = Math.max(ceiling, source.ceiling()) + .001;
      if (sy >= top && y >= top) return true;
      if (y > top && sy < top) {
        double t = (top - sy) / (y - sy);
        x = sx + (x - sx) * t;
        z = sz + (z - sz) * t;
        y = top;
      } else if (sy > top && y < top) {
        double t = (sy - top) / (sy - y);
        sx = sx + (x - sx) * t;
        sz = sz + (z - sz) * t;
        sy = top;
      }
    }
    return VoxelRay.clear(sx, sy, sz, x, y, z, true, this::opaque);
  }

  /**
   * A complete known rectangle proves every horizontal ray through it is known. Cache this once per
   * destination column, not once per voxel/height/corner.
   */
  private boolean knownRectangle(double x, double z) {
    if (lineSource != source) {
      knownColumns.clear();
      lineSource = source;
    }
    int cx = (int) Math.floor(x) >> 4, cz = (int) Math.floor(z) >> 4;
    return knownColumns.computeIfAbsent(
        BlockPos.chunkKey(cx, cz),
        key -> {
          int sx = (int) Math.floor(eyeX) >> 4, sz = (int) Math.floor(eyeZ) >> 4;
          for (int xx = Math.min(sx, cx); xx <= Math.max(sx, cx); xx++)
            for (int zz = Math.min(sz, cz); zz <= Math.max(sz, cz); zz++) {
              long column = BlockPos.chunkKey(xx, zz);
              if (!chunks.containsKey(column) && !source.chunks().containsKey(column)) return false;
            }
          return true;
        });
  }

  /** Capture our own terrain copy, leaving all outgoing chunk contents unchanged. */
  Column accept(Column source, int minY) {
    Terrain terrain = new Terrain(source, minY);
    chunks.put(terrain.key(), terrain);
    knownColumns.clear();
    lastTerrain = null;
    for (int section = 0; section < terrain.states.length; section++)
      for (int i = 0; i < 4096; i++)
        if (occlusion.test(terrain.state(section * 4096 + i)))
          ceiling = Math.max(ceiling, minY + section * 16 + (i >> 8) + 1);
    return source;
  }

  void block(BlockPos pos, int state) {
    Terrain t = chunks.get(pos.chunkKey());
    if (t == null || !t.contains(pos.y())) return;
    int index = t.index(pos);
    t.states[index >> 12].set(pos.x() & 15, pos.y() & 15, pos.z() & 15, state);
    if (occlusion.test(state)) ceiling = Math.max(ceiling, pos.y() + 1);
  }

  private boolean enclosed(BlockPos p) {
    // Never reject the eye cell, even if the camera is clipped into a solid block.
    if ((int) Math.floor(eyeX) == p.x()
        && (int) Math.floor(eyeY) == p.y()
        && (int) Math.floor(eyeZ) == p.z()) return false;
    return opaque(p.x() - 1, p.y(), p.z())
        && opaque(p.x() + 1, p.y(), p.z())
        && opaque(p.x(), p.y() - 1, p.z())
        && opaque(p.x(), p.y() + 1, p.z())
        && opaque(p.x(), p.y(), p.z() - 1)
        && opaque(p.x(), p.y(), p.z() + 1);
  }

  boolean opaque(int x, int y, int z) {
    long key = BlockPos.chunkKey(x >> 4, z >> 4);
    Terrain t = lastTerrain;
    if (t == null || lastKey != key) {
      t = chunks.get(key);
      lastKey = key;
      lastTerrain = t;
    }
    if (t == null) return source == null || source.opaque(x, y, z);
    if (!t.contains(y)) return false;
    int id = t.states[(y - t.minY) >> 4].get(x & 15, y & 15, z & 15);
    return occlusion.test(id);
  }

  private static final class Terrain {
    final int x, z, minY;
    final DataPalette[] states;

    Terrain(Column source, int minY) {
      x = source.getX();
      z = source.getZ();
      this.minY = minY;
      BaseChunk[] sections = source.getChunks();
      states = new DataPalette[sections.length];
      for (int s = 0; s < sections.length; s++) {
        states[s] = PaletteType.CHUNK.create();
        BaseChunk section = sections[s];
        for (int i = 0; i < 4096; i++)
          states[s].set(
              i & 15,
              i >> 8,
              (i >> 4) & 15,
              section == null ? 0 : section.getBlockId(i & 15, i >> 8, (i >> 4) & 15));
      }
    }

    long key() {
      return BlockPos.chunkKey(x, z);
    }

    boolean contains(int y) {
      return y >= minY && y < minY + states.length * 16;
    }

    int index(BlockPos pos) {
      return ((pos.y() - minY) << 8) | ((pos.z() & 15) << 4) | (pos.x() & 15);
    }

    int state(int index) {
      return states[index >> 12].get(index & 15, (index >> 8) & 15, (index >> 4) & 15);
    }

  }
}
