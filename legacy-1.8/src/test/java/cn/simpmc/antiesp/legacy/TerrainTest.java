package cn.simpmc.antiesp.legacy;

import static org.junit.jupiter.api.Assertions.*;

import com.github.retrooper.packetevents.protocol.world.chunk.*;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v1_8.Chunk_v1_8;
import com.github.retrooper.packetevents.util.Vector3i;
import java.util.*;
import org.junit.jupiter.api.Test;

class TerrainTest {
  @Test
  void skyRayClippingKeepsTheSameVisibilityAsFullTraversal() {
    Terrain baseline = terrain(), optimized = terrain();
    baseline.camera(2.5, 2.5, 2.5, 2);
    optimized.camera(2.5, 2.5, 2.5, 2);
    baseline.accept(column(true), true);
    optimized.accept(column(true), true);
    for (int y = 0; y < 16; y++)
      for (int z = 0; z < 16; z++) {
        baseline.block(new Vector3i(4, y, z), 16);
        optimized.block(new Vector3i(4, y, z), 16);
      }
    optimized.source =
        new LegacyPlugin.Frame(UUID.randomUUID(), 1, 2.5, 2.5, 2.5, 2, 16, Map.of(), Map.of());
    for (int x = 0; x < 16; x += 3)
      for (int y = 0; y < 256; y += 7)
        for (int z = 0; z < 16; z += 3)
          assertEquals(
              baseline.visible(x, y, z), optimized.visible(x, y, z), x + "," + y + "," + z);
  }

  @Test
  void visibleDistantAirAndBlockAreCorrectInFirstOutputWithoutRecovery() {
    Terrain t = terrain();
    t.camera(1.5, 81.62, .5, 2);
    BaseChunk[] near = new Chunk_v1_8[16];
    t.accept(new Column(0, 0, true, near, new TileEntity[0], new byte[256]), true);
    BaseChunk[] far = new Chunk_v1_8[16];
    far[5] = new Chunk_v1_8(true);
    far[5].set(1, 1, 12, 41 << 4);
    t.accept(new Column(0, 1, true, far, new TileEntity[0], new byte[256]), true);
    Column output = t.accept(new Column(0, 1, true, far, new TileEntity[0], new byte[256]), true);
    assertEquals(41 << 4, output.getChunks()[5].getBlockId(1, 1, 12));
    assertEquals(0, output.getChunks()[5].getBlockId(2, 2, 12));
  }

  private Terrain terrain() {
    boolean[] opaque = new boolean[4096];
    opaque[1] = true;
    return new Terrain(opaque, 16, 256);
  }

  private Column column(boolean full) {
    BaseChunk[] sections = new BaseChunk[16];
    Chunk_v1_8 s = new Chunk_v1_8(true);
    sections[0] = s;
    s.set(2, 2, 2, 56 << 4);
    s.getBlockLight().set(2, 2, 2, 14);
    s.getSkyLight().set(2, 2, 2, 15);
    return new Column(0, 0, full, sections, new TileEntity[0], new byte[256]);
  }

  @Test
  void firstChunkPreservesOreAirAndBothLightsWithoutReplacements() {
    Terrain t = terrain();
    Column original = column(true);
    Column out = t.accept(original, true);
    assertSame(original, out);
    assertEquals(56 << 4, out.getChunks()[0].getBlockId(2, 2, 2));
    assertEquals(0, out.getChunks()[0].getBlockId(3, 2, 2));
    assertNull(out.getChunks()[15]);
    Chunk_v1_8 s = (Chunk_v1_8) out.getChunks()[0];
    assertEquals(15, s.getSkyLight().get(2, 2, 2));
    assertEquals(14, s.getBlockLight().get(2, 2, 2));
    assertEquals(0, out.getTileEntities().length);
  }

  @Test
  void originalSectionNotMutated() {
    Column original = column(true);
    terrain().accept(original, true);
    assertEquals(56 << 4, original.getChunks()[0].getBlockId(2, 2, 2));
    assertEquals(14, ((Chunk_v1_8) original.getChunks()[0]).getBlockLight().get(2, 2, 2));
  }

  @Test
  void partialChunkDoesNotEraseOtherSections() {
    Terrain t = terrain();
    t.accept(column(true), true);
    Column partial = column(false);
    t.accept(partial, true);
    assertEquals(56 << 4, t.chunks.get(0L).real[(2 << 8) | (2 << 4) | 2]);
    assertNotNull(t.chunks.get(0L));
  }

  @Test
  void partialUpdateQueuesChangedCoordinatesAndKeepsOriginalPacketUntouched() {
    Terrain t = terrain();
    Column original = column(true);
    t.accept(original, true);
    Column partial = column(false);
    partial.getChunks()[0].set(2, 2, 2, 133 << 4);
    t.update(partial);
    Vector3i pos = new Vector3i(2, 2, 2);
    assertEquals(133 << 4, t.chunks.get(0L).real[Terrain.index(pos)]);
    assertTrue(t.pending.contains(pos));
    assertEquals(56 << 4, original.getChunks()[0].getBlockId(2, 2, 2));
    assertEquals(133 << 4, partial.getChunks()[0].getBlockId(2, 2, 2));
  }

  @Test
  void hiddenLatestUpdateDoesNotChangeDeliveredCopy() {
    Terrain t = terrain();
    Column original = column(true);
    t.accept(original, true);
    Vector3i p = new Vector3i(2, 2, 2);
    t.block(p, 14 << 4);
    t.block(p, 133 << 4);
    assertEquals(133 << 4, t.chunks.get(0L).real[Terrain.index(p)]);
    assertEquals(56 << 4, original.getChunks()[0].getBlockId(2, 2, 2));
    assertTrue(t.pending.contains(p));
  }

  @Test
  void completeResendContainsRealStatesAgain() {
    Terrain t = terrain();
    t.accept(column(true), true);
    t.block(new Vector3i(0, 0, 0), 56 << 4);
    assertEquals(0, t.accept(column(true), true).getChunks()[0].getBlockId(0, 0, 0));
    assertTrue(t.pending.isEmpty());
  }

  @Test
  void rangeAndUnknownChunksFailClosed() {
    Terrain t = terrain();
    t.accept(column(true), true);
    t.camera(2.5, 2.5, 2.5, 2);
    assertTrue(t.visible(3, 2, 2));
    assertFalse(t.visible(80, 2, 2));
    assertTrue(t.opaque(32, 2, 2));
  }

  @Test
  void wallOccludesTargetAndOpeningRestoresRay() {
    Terrain t = terrain();
    t.accept(column(true), true);
    t.camera(2.5, 2.5, 2.5, 2);
    for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) t.block(new Vector3i(4, y, z), 16);
    assertFalse(t.visible(6, 2, 2));
    t.block(new Vector3i(4, 2, 2), 0);
    assertTrue(t.visible(6, 2, 2));
  }

  @Test
  void hiddenUpdatesCoalesceAndOnlyLatestStateIsSentAfterWallOpens() {
    Terrain t = terrain();
    t.accept(column(true), true);
    t.camera(2.5, 2.5, 2.5, 2);
    for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) t.block(new Vector3i(4, y, z), 16);
    Vector3i p = new Vector3i(6, 2, 2);
    t.block(p, 14 << 4);
    t.block(p, 133 << 4);
    Map<Vector3i, Integer> sent = new HashMap<>();
    t.recoverBlocks(sent::put, 8192, System.nanoTime() + 5_000_000_000L);
    assertFalse(sent.containsKey(p));
    sent.clear();
    t.block(new Vector3i(4, 2, 2), 0);
    t.recoverBlocks(sent::put, 8192, System.nanoTime() + 5_000_000_000L);
    assertEquals(133 << 4, sent.get(p));
    assertFalse(t.pending.contains(p));
  }

  @Test
  void unloadAndWorldResetRemoveSnapshotsAndWork() {
    Terrain t = terrain();
    t.accept(column(true), true);
    t.unload(0, 0);
    assertTrue(t.chunks.isEmpty());
    t.accept(column(true), true);
    t.clear();
    assertTrue(t.chunks.isEmpty());
    assertTrue(t.pending.isEmpty());
  }

  @Test
  void capacityNeverEvictsAndRevealsUnknownTerrain() {
    Terrain t = terrain();
    for (int x = 0; x < 16; x++)
      t.accept(
          new Column(x, 0, true, column(true).getChunks(), new TileEntity[0], new byte[256]), true);
    assertThrows(
        IllegalStateException.class,
        () ->
            t.accept(
                new Column(16, 0, true, column(true).getChunks(), new TileEntity[0], new byte[256]),
                true));
    assertEquals(16, t.chunks.size());
  }

  @Test
  void rayRejectsNonFiniteAndAllowsTargetSurface() {
    assertFalse(VoxelRay.clear(Double.NaN, 0, 0, 2, 0, 0, false, (x, y, z) -> false));
    assertTrue(VoxelRay.clear(.5, .5, .5, 2.5, .5, .5, true, (x, y, z) -> x == 2));
    assertFalse(VoxelRay.clear(.5, .5, .5, 2.5, .5, .5, false, (x, y, z) -> x == 2));
  }
}
