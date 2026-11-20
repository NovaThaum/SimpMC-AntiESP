package cn.simpmc.antiesp;

import cn.simpmc.antiesp.core.BlockPos;
import cn.simpmc.antiesp.core.ViewRange;
import cn.simpmc.antiesp.core.VoxelRay;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.chunk.*;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18.Chunk_v1_18;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.*;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.*;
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
  private final LinkedHashSet<BlockPos> priority = new LinkedHashSet<>();
  Observation source;
  private Observation lineSource;
  private final Map<Long, Boolean> knownColumns = new HashMap<>();
  private int ceiling = Integer.MIN_VALUE;
  private int chunkCursor;
  private int lightCursor;
  private double eyeX = Double.NaN, eyeY, eyeZ;
  private int viewChunks = 2;
  private ViewRange range = new ViewRange(2);
  private int stone;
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
    WrappedBlockState.getDefaultState(VERSION, StateTypes.STONE);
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
    invalidate();
    knownColumns.clear();
    eyeX = x;
    eyeY = y;
    eyeZ = z;
    viewChunks = range;
    this.range = new ViewRange(range);
    int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
    for (int dx = -3; dx <= 3; dx++)
      for (int dy = -3; dy <= 3; dy++)
        for (int dz = -3; dz <= 3; dz++) enqueue(new BlockPos(bx + dx, by + dy, bz + dz), true);
  }

  void clear() {
    chunks.clear();
    knownColumns.clear();
    priority.clear();
    lastTerrain = null;
    chunkCursor = 0;
    eyeX = Double.NaN;
    ceiling = Integer.MIN_VALUE;
  }

  void unload(long key) {
    chunks.remove(key);
    knownColumns.clear();
    priority.removeIf(pos -> pos.chunkKey() == key);
    invalidate();
  }

  int size() {
    return chunks.size();
  }

  boolean pending() {
    return chunks.values().stream().anyMatch(t -> t.remaining > 0);
  }

  boolean contains(long key) {
    return chunks.containsKey(key);
  }

  void release(
      com.github.retrooper.packetevents.protocol.player.User user,
      java.util.function.LongPredicate sent) {
    for (Terrain t : chunks.values())
      if (sent.test(t.key())) {
        BaseChunk[] sections = new BaseChunk[t.states.length];
        for (int s = 0; s < sections.length; s++) {
          int count = 0;
          for (int i = 0; i < 4096; i++)
            if (!WrappedBlockState.getByGlobalId(VERSION, t.state(s * 4096 + i), false)
                .getType()
                .isAir()) count++;
          sections[s] = new Chunk_v1_18(VERSION, count, t.states[s], t.biomes[s]);
        }
        BitSet all = new BitSet();
        all.set(0, t.states.length * 4096);
        BitSet mask = new BitSet();
        mask.set(0, t.states.length + 2);
        LightData light =
            new LightData(
                false,
                (BitSet) mask.clone(),
                mask,
                new BitSet(),
                new BitSet(),
                t.sky.length,
                t.block.length,
                t.filtered(t.sky, all),
                t.filtered(t.block, all));
        user.sendPacketSilently(
            new WrapperPlayServerChunkData(
                new Column(
                    t.x,
                    t.z,
                    true,
                    sections,
                    t.tiles.values().toArray(TileEntity[]::new),
                    Map.<HeightmapType, long[]>of()),
                light));
      }
    clear();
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

  void invalidate() {
    lastTerrain = null;
    for (Terrain t : chunks.values()) {
      t.remaining = t.states.length * 4096;
      t.lightVisible.clear();
    }
  }

  Column mask(Column source, int minY) {
    stone = WrappedBlockState.getDefaultState(VERSION, StateTypes.STONE).getGlobalId();
    Terrain terrain = new Terrain(source, minY);
    if (Double.isFinite(eyeY))
      terrain.cursor = Math.clamp(((int) eyeY - minY) >> 4, 0, terrain.states.length - 1) * 4096;
    chunks.put(terrain.key(), terrain);
    knownColumns.clear();
    for (int section = 0; section < terrain.states.length; section++)
      for (int i = 0; i < 4096; i++)
        if (occlusion.test(terrain.state(section * 4096 + i)))
          ceiling = Math.max(ceiling, minY + section * 16 + (i >> 8) + 1);
    invalidate();
    BaseChunk[] output = new BaseChunk[terrain.states.length];
    for (int section = 0; section < output.length; section++) {
      DataPalette palette = PaletteType.CHUNK.create();
      int count = 0;
      for (int local = 0; local < 4096; local++) {
        int index = section * 4096 + local;
        BlockPos pos = terrain.position(index);
        boolean visible = visible(pos);
        if (visible) {
          terrain.revealed.set(index);
          terrain.lightVisible.set(index);
        }
        int state = visible ? terrain.state(index) : stone;
        palette.set(local & 15, local >> 8, (local >> 4) & 15, state);
        if (!WrappedBlockState.getByGlobalId(VERSION, state, false).getType().isAir()) count++;
      }
      // A new palette is essential: editing the old palette leaves hidden IDs in its entries.
      output[section] = new Chunk_v1_18(VERSION, count, palette, terrain.biomes[section]);
    }
    TileEntity[] tiles =
        terrain.tiles.entrySet().stream()
            .filter(e -> terrain.revealed.get(e.getKey()))
            .map(Map.Entry::getValue)
            .toArray(TileEntity[]::new);
    // Omit true heightmaps: they also describe terrain outside the visible set.
    return new Column(
        source.getX(), source.getZ(), true, output, tiles, Map.<HeightmapType, long[]>of());
  }

  void block(BlockPos pos, int state) {
    Terrain t = chunks.get(pos.chunkKey());
    if (t == null || !t.contains(pos.y())) return;
    int index = t.index(pos);
    t.states[index >> 12].set(pos.x() & 15, pos.y() & 15, pos.z() & 15, state);
    t.tiles.remove(index);
    if (occlusion.test(state)) ceiling = Math.max(ceiling, pos.y() + 1);
    // Keep the reveal bit: it represents what the client knows, not the new state.
    invalidate();
    neighbours(pos, true);
  }

  void tile(BlockPos pos, TileEntity tile) {
    Terrain t = chunks.get(pos.chunkKey());
    if (t != null && t.contains(pos.y())) t.tiles.put(t.index(pos), tile);
  }

  void delivered(BlockPos pos) {
    Terrain t = chunks.get(pos.chunkKey());
    if (t != null && t.contains(pos.y())) t.revealed.set(t.index(pos));
  }

  void light(int x, int z, LightData update) {
    Terrain t = chunks.get(BlockPos.chunkKey(x, z));
    if (t != null) t.mergeLight(update);
  }

  LightData filteredLight(int x, int z) {
    Terrain t = chunks.get(BlockPos.chunkKey(x, z));
    if (t == null) return null;
    BitSet mask = new BitSet();
    mask.set(0, t.states.length + 2);
    return filteredLight(t, mask);
  }

  private LightData filteredLight(Terrain t, BitSet mask) {
    byte[][] sky = t.filtered(t.sky, t.lightVisible, mask),
        block = t.filtered(t.block, t.lightVisible, mask);
    return new LightData(
        false,
        (BitSet) mask.clone(),
        mask,
        new BitSet(),
        new BitSet(),
        sky.length,
        block.length,
        sky,
        block);
  }

  /** Round-robin, bounded recovery, including air and tile NBT from initial chunk packets. */
  void recover(
      ViewerState state,
      Visibility visibility,
      int checks,
      long deadline,
      com.github.retrooper.packetevents.protocol.player.User user,
      boolean bypass) {
    if (chunks.isEmpty()) return;
    List<Terrain> order = new ArrayList<>(chunks.values());
    Map<BlockPos, List<WrapperPlayServerMultiBlockChange.EncodedBlock>> batches =
        new LinkedHashMap<>();
    List<com.github.retrooper.packetevents.wrapper.PacketWrapper<?>> tiles = new ArrayList<>();
    int exhausted = 0;
    int attempt = 0;
    while (checks-- > 0
        && System.nanoTime() < deadline
        && (exhausted < order.size() || !priority.isEmpty())) {
      Terrain t;
      int index;
      int mode = attempt++ & 3;
      if (!priority.isEmpty() && mode != 0) {
        BlockPos pos = priority.removeFirst();
        t = chunks.get(pos.chunkKey());
        if (t == null || !t.contains(pos.y())) continue;
        index = t.index(pos);
      } else {
        t = order.get(Math.floorMod(chunkCursor++, order.size()));
        if (t.remaining <= 0) {
          exhausted++;
          continue;
        }
        exhausted = 0;
        if (mode != 0) {
          // Reserve most work for the camera's vertical neighbourhood. Keep a separate cursor
          // so continuous movement cannot restart the scan at the same hidden cell every tick.
          int local = Math.floorMod(t.nearCursor++, 12288);
          int offset = (local >> 12) == 0 ? 0 : (local >> 12) == 1 ? 1 : -1;
          int section = Math.clamp(((int) Math.floor(eyeY) - t.minY) >> 4, 0, t.states.length - 1);
          section = Math.clamp(section + offset, 0, t.states.length - 1);
          index = section * 4096 + (local & 4095);
        } else {
          index = Math.floorMod(t.cursor++, t.states.length * 4096);
          t.remaining--;
        }
      }
      if (t.revealed.get(index) && t.lightVisible.get(index)) continue;
      BlockPos pos = t.position(index);
      if (!bypass && (enclosed(pos) || !visibility.block(pos))) continue;
      if (!t.lightVisible.get(index)) {
        t.lightVisible.set(index);
        t.lightDirty.set((index >> 12) + 1);
      }
      if (t.revealed.get(index)) continue;
      t.revealed.set(index);
      neighbours(pos, false);
      // Pending contains the newest state/NBT. It must win over the initial chunk snapshot.
      ViewerState.Update pending = state.pending.remove(pos);
      state.pendingChecksRemaining = Math.min(state.pendingChecksRemaining, state.pending.size());
      int id =
          pending != null && pending.block() instanceof WrapperPlayServerBlockChange b
              ? b.getBlockId()
              : t.state(index);
      if (id != stone || pending != null && pending.block() != null) {
        BlockPos section = new BlockPos(pos.x() >> 4, pos.y() >> 4, pos.z() >> 4);
        batches
            .computeIfAbsent(section, key -> new ArrayList<>())
            .add(new WrapperPlayServerMultiBlockChange.EncodedBlock(id, pos.x(), pos.y(), pos.z()));
      }
      TileEntity tile = t.tiles.get(index);
      if (pending != null && pending.tile() != null) tiles.add(pending.tile());
      else if (tile != null)
        tiles.add(
            new WrapperPlayServerBlockEntityData(
                new Vector3i(pos.x(), pos.y(), pos.z()), tile.getType(), tile.getNBT()));
      state.restoredBlocks++;
    }
    batches.forEach(
        (pos, blocks) ->
            user.sendPacketSilently(
                new WrapperPlayServerMultiBlockChange(
                    new Vector3i(pos.x(), pos.y(), pos.z()),
                    null,
                    blocks.toArray(WrapperPlayServerMultiBlockChange.EncodedBlock[]::new))));
    for (var tile : tiles) user.sendPacketSilently(tile);
    // Bound serialization too: send changed light sections in at most two columns per tick.
    int lights = 2;
    for (int n = 0; n < order.size() && lights > 0; n++) {
      Terrain t = order.get(Math.floorMod(lightCursor++, order.size()));
      if (t.lightDirty.isEmpty()) continue;
      BitSet mask = (BitSet) t.lightDirty.clone();
      t.lightDirty.clear();
      user.sendPacketSilently(new WrapperPlayServerUpdateLight(t.x, t.z, filteredLight(t, mask)));
      lights--;
    }
  }

  private boolean inRange(BlockPos p) {
    return Double.isFinite(eyeX) && range.contains(eyeX, eyeZ, p.x() + .5, p.z() + .5);
  }

  private void neighbours(BlockPos pos, boolean urgent) {
    enqueue(new BlockPos(pos.x() - 1, pos.y(), pos.z()), urgent);
    enqueue(new BlockPos(pos.x() + 1, pos.y(), pos.z()), urgent);
    enqueue(new BlockPos(pos.x(), pos.y() - 1, pos.z()), urgent);
    enqueue(new BlockPos(pos.x(), pos.y() + 1, pos.z()), urgent);
    enqueue(new BlockPos(pos.x(), pos.y(), pos.z() - 1), urgent);
    enqueue(new BlockPos(pos.x(), pos.y(), pos.z() + 1), urgent);
  }

  private void enqueue(BlockPos pos, boolean urgent) {
    Terrain t = chunks.get(pos.chunkKey());
    if (t == null || !t.contains(pos.y()) || t.revealed.get(t.index(pos))) return;
    boolean queued = priority.contains(pos);
    if (priority.size() >= 16384 && !queued) return;
    if (urgent) priority.addFirst(pos);
    else if (!queued) priority.addLast(pos);
  }

  private boolean enclosed(BlockPos p) {
    // Never mask the eye cell, even if the camera is clipped into a solid block.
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
    final DataPalette[] states, biomes;
    final BitSet revealed = new BitSet();
    final BitSet lightVisible = new BitSet();
    final BitSet lightDirty = new BitSet();
    final Map<Integer, TileEntity> tiles = new HashMap<>();
    final byte[][] sky, block;
    int cursor, nearCursor, remaining;

    Terrain(Column source, int minY) {
      x = source.getX();
      z = source.getZ();
      this.minY = minY;
      BaseChunk[] sections = source.getChunks();
      states = new DataPalette[sections.length];
      biomes = new DataPalette[sections.length];
      sky = new byte[sections.length + 2][];
      block = new byte[sections.length + 2][];
      for (int s = 0; s < sections.length; s++) {
        states[s] = PaletteType.CHUNK.create();
        biomes[s] = PaletteType.BIOME.create();
        BaseChunk section = sections[s];
        for (int i = 0; i < 4096; i++)
          states[s].set(
              i & 15,
              i >> 8,
              (i >> 4) & 15,
              section == null ? 0 : section.getBlockId(i & 15, i >> 8, (i >> 4) & 15));
        if (section instanceof Chunk_v1_18 modern)
          for (int i = 0; i < 64; i++)
            biomes[s].set(
                i & 3,
                i >> 4,
                (i >> 2) & 3,
                modern.getBiomeData().get(i & 3, i >> 4, (i >> 2) & 3));
      }
      for (TileEntity tile : source.getTileEntities()) {
        BlockPos pos = new BlockPos((x << 4) + tile.getX(), tile.getY(), (z << 4) + tile.getZ());
        if (contains(pos.y())) tiles.put(index(pos), tile);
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

    BlockPos position(int index) {
      return new BlockPos(
          (x << 4) + (index & 15), minY + (index >> 8), (z << 4) + ((index >> 4) & 15));
    }

    int state(int index) {
      return states[index >> 12].get(index & 15, (index >> 8) & 15, (index >> 4) & 15);
    }

    void mergeLight(LightData light) {
      merge(sky, light.getSkyLightMask(), light.getEmptySkyLightMask(), light.getSkyLightArray());
      merge(
          block,
          light.getBlockLightMask(),
          light.getEmptyBlockLightMask(),
          light.getBlockLightArray());
    }

    static void merge(byte[][] target, BitSet mask, BitSet empty, byte[][] values) {
      for (int i = empty.nextSetBit(0); i >= 0 && i < target.length; i = empty.nextSetBit(i + 1))
        target[i] = null;
      int n = 0;
      for (int i = mask.nextSetBit(0); i >= 0; i = mask.nextSetBit(i + 1)) {
        if (i < target.length) target[i] = values[n].clone();
        n++;
      }
    }

    byte[][] filtered(byte[][] original, BitSet visible) {
      BitSet mask = new BitSet();
      mask.set(0, original.length);
      return filtered(original, visible, mask);
    }

    byte[][] filtered(byte[][] original, BitSet visible, BitSet mask) {
      byte[][] result = new byte[mask.cardinality()][2048];
      // Padding sections remain uniform. Real light is disclosed only in revealed cells.
      int out = 0;
      for (int section = mask.nextSetBit(0);
          section >= 0;
          section = mask.nextSetBit(section + 1), out++) {
        if (section == 0 || section >= original.length - 1 || original[section] == null) continue;
        for (int i = 0; i < 4096; i++)
          if (visible.get((section - 1) * 4096 + i)) {
            int shift = (i & 1) * 4;
            result[out][i >> 1] |= (byte) (original[section][i >> 1] & (15 << shift));
          }
      }
      return result;
    }
  }
}
