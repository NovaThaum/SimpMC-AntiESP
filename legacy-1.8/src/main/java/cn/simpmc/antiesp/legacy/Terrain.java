package cn.simpmc.antiesp.legacy;

import com.github.retrooper.packetevents.protocol.world.chunk.*;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v1_8.Chunk_v1_8;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import java.util.*;
import java.util.function.Consumer;

/** Owned by the connection serial worker. Reads only immutable Bukkit snapshots. */
final class Terrain {
  static final int STONE = 16; // protocol 47: block ID << 4 | legacy data
  final LinkedHashMap<Long, Slice> chunks = new LinkedHashMap<Long, Slice>();
  final Map<Vector3i, PacketWrapper<?>> tiles = new LinkedHashMap<Vector3i, PacketWrapper<?>>();
  final LinkedHashSet<Vector3i> priority = new LinkedHashSet<Vector3i>();
  final boolean[] opacity;
  final int limit, tileLimit;
  LegacyPlugin.Frame source;
  double x, y, z;
  int range = 2, cursor;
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
    priority.clear();
    cursor = 0;
    ceiling = 0;
  }

  void unload(int x, int z) {
    chunks.remove(key(x, z));
    tiles.keySet().removeIf(p -> (p.getX() >> 4) == x && (p.getZ() >> 4) == z);
    priority.removeIf(p -> (p.getX() >> 4) == x && (p.getZ() >> 4) == z);
  }

  void camera(double x, double y, double z, int range) {
    if ((int) Math.floor(this.x) != (int) Math.floor(x)
        || (int) Math.floor(this.y) != (int) Math.floor(y)
        || (int) Math.floor(this.z) != (int) Math.floor(z))
      seed((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
    this.x = x;
    this.y = y;
    this.z = z;
    this.range = range;
  }

  void seed(int x, int y, int z) {
    for (int dx = -3; dx <= 3; dx++)
      for (int dy = -3; dy <= 3; dy++)
        for (int dz = -3; dz <= 3; dz++) enqueue(new Vector3i(x + dx, y + dy, z + dz));
  }

  void enqueue(Vector3i p) {
    if (p.getY() >= 0 && p.getY() < 256 && priority.size() < 16384) priority.add(p);
  }

  void neighbors(int x, int y, int z) {
    enqueue(new Vector3i(x - 1, y, z));
    enqueue(new Vector3i(x + 1, y, z));
    enqueue(new Vector3i(x, y - 1, z));
    enqueue(new Vector3i(x, y + 1, z));
    enqueue(new Vector3i(x, y, z - 1));
    enqueue(new Vector3i(x, y, z + 1));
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
    BitSet sections = new BitSet(16);
    for (int s = 0; s < 16; s++) {
      BaseChunk section = s < incoming.length ? incoming[s] : null;
      if (section == null && !column.isFullChunk()) continue;
      sections.set(s);
      for (int i = 0; i < 4096; i++) {
        int xx = i & 15, yy = i >> 8, zz = (i >> 4) & 15, index = s * 4096 + i;
        slice.real[index] = section == null ? 0 : section.getBlockId(xx, yy, zz);
        int type = slice.real[index] >> 4;
        if (type >= 0 && type < opacity.length && opacity[type])
          ceiling = Math.max(ceiling, (index >> 8) + 1);
        slice.shown[index] = STONE;
        slice.block[index] =
            section == null ? 0 : (byte) ((Chunk_v1_8) section).getBlockLight().get(xx, yy, zz);
        slice.sky[index] =
            section == null
                ? (byte) (sky ? 15 : 0)
                : (byte)
                    (sky && ((Chunk_v1_8) section).getSkyLight() != null
                        ? ((Chunk_v1_8) section).getSkyLight().get(xx, yy, zz)
                        : 0);
        slice.shownBlock[index] = 0;
        slice.shownSky[index] = 0;
      }
    }
    chunks.put(key, slice);
    seed((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
    return slice.output(column.isFullChunk(), sections);
  }

  /** Classify the complete outgoing column before any byte is sent; no radius/budget mask. */
  Column classify(int cx, int cz, boolean full, BaseChunk[] incoming) {
    Slice t = chunks.get(key(cx, cz));
    BitSet sections = new BitSet(16);
    for (int s = 0; s < 16; s++) {
      if (!full && (s >= incoming.length || incoming[s] == null)) continue;
      sections.set(s);
      for (int local = 0; local < 4096; local++) {
        int i = s * 4096 + local,
            bx = cx * 16 + (local & 15),
            by = i >> 8,
            bz = cz * 16 + ((local >> 4) & 15);
        if (visible(bx, by, bz)) {
          t.shown[i] = t.real[i];
          t.shownBlock[i] = t.block[i];
          t.shownSky[i] = t.sky[i];
        }
      }
    }
    return t.output(full, sections);
  }

  void block(Vector3i p, int state) {
    Slice t = chunks.get(key(p.getX() >> 4, p.getZ() >> 4));
    if (t == null || p.getY() < 0 || p.getY() > 255) return;
    t.real[index(p)] = state;
    int type = state >> 4;
    if (type >= 0 && type < opacity.length && opacity[type])
      ceiling = Math.max(ceiling, p.getY() + 1);
    // A replaced tile must not replay old NBT later.
    tiles.remove(p);
    t.scan = ((Math.max(0, Math.min(255, p.getY())) >> 4) * 4096);
    enqueue(p);
    neighbors(p.getX(), p.getY(), p.getZ());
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

  void recover(Consumer<PacketWrapper<?>> send, int checks, long deadline) {
    if (chunks.isEmpty()) return;
    long started = System.nanoTime();
    long scanDeadline = started + Math.max(0, deadline - started) * 3 / 4;
    List<Slice> list = new ArrayList<Slice>(chunks.values());
    Slice t = list.get(Math.floorMod(cursor++, list.size()));
    Map<Slice, BitSet> changed = new LinkedHashMap<Slice, BitSet>();
    // Alternate the eye-height region and the whole column to avoid high/low starvation.
    int eyeSection = Math.max(0, Math.min(15, (int) Math.floor(y) >> 4));
    for (int n = 0; n < checks && System.nanoTime() < scanDeadline; n++) {
      int i;
      Slice target = t;
      if ((n & 3) != 3 && !priority.isEmpty()) {
        Iterator<Vector3i> it = priority.iterator();
        Vector3i p = it.next();
        it.remove();
        target = chunks.get(key(p.getX() >> 4, p.getZ() >> 4));
        if (target == null) continue;
        i = index(p);
      } else if ((n & 1) == 0) {
        int local = t.nearScan++ % (3 * 4096);
        int section = Math.floorMod(eyeSection - 1 + local / 4096, 16);
        i = section * 4096 + local % 4096;
      } else i = (t.scan++ & 65535);
      int bx = target.x * 16 + (i & 15), by = i >> 8, bz = target.z * 16 + ((i >> 4) & 15);
      if (!visible(bx, by, bz)) continue;
      if (target.shown[i] != target.real[i]
          || target.shownBlock[i] != target.block[i]
          || target.shownSky[i] != target.sky[i]) {
        target.shown[i] = target.real[i];
        target.shownBlock[i] = target.block[i];
        target.shownSky[i] = target.sky[i];
        BitSet bits = changed.get(target);
        if (bits == null) {
          bits = new BitSet(16);
          changed.put(target, bits);
        }
        bits.set(i >> 12);
        neighbors(bx, by, bz);
      }
    }
    for (Map.Entry<Slice, BitSet> entry : changed.entrySet())
      send.accept(new WrapperPlayServerChunkData(entry.getKey().output(false, entry.getValue())));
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
          && owner.shown[index(p)] == owner.real[index(p)]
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
    final boolean skylight;
    final byte[] biomes;
    final int[] real = new int[65536], shown = new int[65536];
    final byte[] block = new byte[65536],
        sky = new byte[65536],
        shownBlock = new byte[65536],
        shownSky = new byte[65536];
    int scan, nearScan;

    Slice(int x, int z, boolean sky, byte[] biomes) {
      this.x = x;
      this.z = z;
      this.skylight = sky;
      this.biomes = biomes == null ? new byte[256] : biomes.clone();
      Arrays.fill(shown, STONE);
    }

    Column output(boolean full, BitSet included) {
      BaseChunk[] sections = new Chunk_v1_8[16];
      for (int s = included.nextSetBit(0); s >= 0; s = included.nextSetBit(s + 1)) {
        Chunk_v1_8 section = new Chunk_v1_8(skylight);
        for (int i = 0; i < 4096; i++) {
          int xx = i & 15, yy = i >> 8, zz = (i >> 4) & 15, k = s * 4096 + i;
          section.set(xx, yy, zz, shown[k]);
          section.getBlockLight().set(xx, yy, zz, shownBlock[k]);
          if (skylight) section.getSkyLight().set(xx, yy, zz, shownSky[k]);
        }
        sections[s] = section;
      }
      return new Column(x, z, full, sections, new TileEntity[0], full ? biomes.clone() : null);
    }
  }
}
