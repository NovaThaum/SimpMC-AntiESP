package cn.simpmc.antiesp.legacy;

import com.github.retrooper.packetevents.protocol.world.chunk.*;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v1_8.Chunk_v1_8;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.BiConsumer;

/** Owned by the connection serial worker. Reads only immutable Bukkit snapshots. */
final class Terrain {
  final LinkedHashMap<Long, Slice> chunks = new LinkedHashMap<Long, Slice>();
  final Map<Vector3i, PacketWrapper<?>> tiles = new LinkedHashMap<Vector3i, PacketWrapper<?>>();
  final LinkedHashSet<Vector3i> pending = new LinkedHashSet<Vector3i>();
  final boolean[] opacity;
  final int limit, tileLimit;
  final int pendingLimit = 32768;
  LegacyPlugin.Frame source;
  double x, y, z;
  int range = 2;
  int ceiling;

  Terrain(boolean[] opacity, int limit, int tileLimit) {
    this.opacity = opacity;
    this.limit = limit;
    this.tileLimit = tileLimit;
  }

  static long key(int x, int z) {
    return ((long) x << 32) ^ (z & 0xffffffffL);
  }

  void clear() {
    chunks.clear();
    tiles.clear();
    pending.clear();
    ceiling = 0;
  }

  void unload(int x, int z) {
    chunks.remove(key(x, z));
    tiles.keySet().removeIf(p -> (p.getX() >> 4) == x && (p.getZ() >> 4) == z);
    pending.removeIf(p -> (p.getX() >> 4) == x && (p.getZ() >> 4) == z);
  }

  void camera(double x, double y, double z, int range) {
    this.x = x;
    this.y = y;
    this.z = z;
    this.range = range;
  }

  Column accept(Column column, boolean sky) {
    long key = key(column.getX(), column.getZ());
    Slice old = chunks.get(key);
    if (old == null && chunks.size() >= limit)
      throw new IllegalStateException("Chunk snapshot limit");
    Slice slice;
    if (column.isFullChunk() || old == null) {
      unload(column.getX(), column.getZ());
      slice = new Slice(column.getX(), column.getZ(), sky, column.getBiomeDataBytes());
    } else slice = old;
    BaseChunk[] incoming = column.getChunks();
    for (int s = 0; s < 16; s++) {
      BaseChunk section = s < incoming.length ? incoming[s] : null;
      if (section == null && !column.isFullChunk()) continue;
      for (int i = 0; i < 4096; i++) {
        int xx = i & 15, yy = i >> 8, zz = (i >> 4) & 15, index = s * 4096 + i;
        slice.real[index] = (char) (section == null ? 0 : section.getBlockId(xx, yy, zz));
        int type = slice.real[index] >> 4;
        if (type >= 0 && type < opacity.length && opacity[type])
          ceiling = Math.max(ceiling, (index >> 8) + 1);
      }
    }
    chunks.put(key, slice);
    return column;
  }

  /** Partial columns are updates: queue changed coordinates, never forward hidden new states. */
  void update(Column column) {
    Slice owner = chunks.get(key(column.getX(), column.getZ()));
    if (owner == null) return;
    BaseChunk[] sections = column.getChunks();
    for (int section = 0; section < Math.min(16, sections.length); section++) {
      if (sections[section] == null) continue;
      for (int i = 0; i < 4096; i++) {
        int xx = i & 15, yy = i >> 8, zz = (i >> 4) & 15;
        int state = sections[section].getBlockId(xx, yy, zz);
        if (state != owner.real[section * 4096 + i])
          block(new Vector3i(column.getX() * 16 + xx, section * 16 + yy, column.getZ() * 16 + zz), state);
      }
    }
  }

  void block(Vector3i p, int state) {
    Slice t = chunks.get(key(p.getX() >> 4, p.getZ() >> 4));
    if (t == null || p.getY() < 0 || p.getY() > 255) return;
    t.real[index(p)] = (char) state;
    int type = state >> 4;
    if (type >= 0 && type < opacity.length && opacity[type])
      ceiling = Math.max(ceiling, p.getY() + 1);
    // A replaced tile must not replay old NBT later.
    tiles.remove(p);
    if (!pending.contains(p) && pending.size() >= pendingLimit)
      throw new IllegalStateException("Pending block update limit");
    pending.add(p);
  }

  void tile(Vector3i p, PacketWrapper<?> packet) {
    if (!chunks.containsKey(key(p.getX() >> 4, p.getZ() >> 4))) return;
    if (!tiles.containsKey(p) && tiles.size() >= tileLimit)
      throw new IllegalStateException("Tile queue limit");
    tiles.put(p, packet);
  }

  static int index(Vector3i p) {
    return (p.getY() << 8) | ((p.getZ() & 15) << 4) | (p.getX() & 15);
  }

  boolean opaque(int x, int y, int z) {
    if (y < 0 || y > 255) return false;
    Slice t = chunks.get(key(x >> 4, z >> 4));
    int id;
    if (t == null) {
      org.bukkit.ChunkSnapshot snapshot =
          source == null ? null : source.chunks().get(key(x >> 4, z >> 4));
      if (snapshot == null) return true;
      id = snapshot.getBlockTypeId(x & 15, y, z & 15);
    } else id = t.real[(y << 8) | ((z & 15) << 4) | (x & 15)] >> 4;
    return id < 0 || id >= opacity.length || opacity[id];
  }

  boolean visible(Vector3i p) {
    return visible(p.getX(), p.getY(), p.getZ());
  }

  boolean visible(int bx, int by, int bz) {
    // The server already selected the columns sent to this connection. Do not add
    // another block-distance cutoff inside a legitimately delivered column.
    if (by < 0 || by > 255) return false;
    if (opaque(bx - 1, by, bz)
        && opaque(bx + 1, by, bz)
        && opaque(bx, by - 1, bz)
        && opaque(bx, by + 1, bz)
        && opaque(bx, by, bz - 1)
        && opaque(bx, by, bz + 1)) return false;
    if (ray(bx + .5, by + .5, bz + .5)) return true;
    for (int dx = 0; dx < 2; dx++)
      for (int dy = 0; dy < 2; dy++)
        for (int dz = 0; dz < 2; dz++)
          if (ray(
              bx + (dx == 0 ? .02 : .98), by + (dy == 0 ? .02 : .98), bz + (dz == 0 ? .02 : .98)))
            return true;
    return false;
  }

  private boolean ray(double bx, double by, double bz) {
    double sx = x, sy = y, sz = z;
    if (source != null && knownLine(bx, bz)) {
      double top = Math.max(ceiling, source.ceiling()) + .001;
      if (sy >= top && by >= top) return true;
      if (by > top && sy < top) {
        double t = (top - sy) / (by - sy);
        bx = sx + (bx - sx) * t;
        bz = sz + (bz - sz) * t;
        by = top;
      } else if (sy > top && by < top) {
        double t = (sy - top) / (sy - by);
        sx = sx + (bx - sx) * t;
        sz = sz + (bz - sz) * t;
        sy = top;
      }
    }
    return VoxelRay.clear(sx, sy, sz, bx, by, bz, true, this::opaque);
  }

  private boolean knownLine(double ex, double ez) {
    return VoxelRay.clear(
        x / 16,
        .5,
        z / 16,
        ex / 16,
        .5,
        ez / 16,
        false,
        (cx, cy, cz) ->
            !chunks.containsKey(key(cx, cz)) && !source.chunks().containsKey(key(cx, cz)));
  }

  void delivered(Vector3i pos) {
    pending.remove(pos);

  }

  void recoverBlocks(BiConsumer<Vector3i, Integer> send, int checks, long deadline) {
    int remaining = Math.min(checks, pending.size());
    while (remaining-- > 0 && !pending.isEmpty() && System.nanoTime() < deadline) {
      Vector3i pos = pending.removeFirst();
      Slice owner = chunks.get(key(pos.getX() >> 4, pos.getZ() >> 4));
      if (owner == null) continue;
      if (visible(pos)) {
        send.accept(pos, (int) owner.real[index(pos)]);
        delivered(pos);
      } else pending.addLast(pos);
    }
  }

  void recover(Consumer<PacketWrapper<?>> send, int checks, long deadline) {
    long started = System.nanoTime();
    long blockDeadline = started + Math.max(0, deadline - started) * 3 / 4;
    recoverBlocks((pos, id) -> send.accept(new WrapperPlayServerBlockChange(pos, id)), checks, blockDeadline);
    Iterator<Map.Entry<Vector3i, PacketWrapper<?>>> iterator = tiles.entrySet().iterator();
    int examined = 0;
    List<Map.Entry<Vector3i, PacketWrapper<?>>> deferred =
        new ArrayList<Map.Entry<Vector3i, PacketWrapper<?>>>();
    while (iterator.hasNext() && examined++ < 256 && System.nanoTime() < deadline) {
      Map.Entry<Vector3i, PacketWrapper<?>> entry = iterator.next();
      Vector3i p = entry.getKey();
      Slice owner = chunks.get(key(p.getX() >> 4, p.getZ() >> 4));
      if (owner != null
          && p.getY() >= 0
          && p.getY() < 256
          && !pending.contains(p)
          && visible(p)) {
        send.accept(entry.getValue());
        iterator.remove();
      } else {
        deferred.add(new AbstractMap.SimpleEntry<Vector3i, PacketWrapper<?>>(entry));
        iterator.remove();
      }
    }
    for (Map.Entry<Vector3i, PacketWrapper<?>> entry : deferred)
      tiles.put(entry.getKey(), entry.getValue());
  }

  static final class Slice {
    final int x, z;
    final char[] real = new char[65536];

    Slice(int x, int z, boolean sky, byte[] biomes) {
      this.x = x;
      this.z = z;
    }
  }
}
