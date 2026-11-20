package cn.simpmc.antiesp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import cn.simpmc.antiesp.core.BlockPos;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.chunk.*;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18.Chunk_v1_18;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateType;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import com.github.retrooper.packetevents.util.LogManager;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import java.util.*;
import org.bukkit.Location;
import org.bukkit.World;
import org.junit.jupiter.api.*;

class ChunkPrivacyTest {
  @Test
  void firstChunkDoesNotUseTwentyFourBlockRadiusForVisibleAir() {
    ChunkPrivacy privacy = new ChunkPrivacy(value -> value != 0);
    privacy.camera(1.5, 1.62, 1.5, 3);
    BaseChunk section = new Chunk_v1_18(VERSION);
    section.set(0, 0, 0, 0);
    // Same column, 30 blocks above the eye: inside view range and unobstructed.
    BaseChunk upper = new Chunk_v1_18(VERSION);
    upper.set(0, 0, 0, 0);
    Column masked =
        privacy.mask(
            new Column(0, 0, true, new BaseChunk[] {section, upper}, new TileEntity[0]), 0);
    assertEquals(0, masked.getChunks()[1].getBlockId(1, 15, 1));
  }

  @Test
  void capturedBoundsUseTheSameWorkerOcclusionForPlayersMobsAndSmallItems() {
    ChunkPrivacy terrain = privacy();
    terrain.mask(column(), 0);
    Observation frame =
        new Observation(
            UUID.randomUUID(),
            UUID.randomUUID(),
            1.5,
            1.62,
            1.5,
            3,
            0,
            256,
            16,
            false,
            1,
            Map.of(),
            Map.of());
    Visibility visibility = new Visibility(frame, terrain);
    UUID target = UUID.randomUUID();
    var behind = new Observation.Target(2, target, 8.2, 1, 1.2, 8.8, 2.8, 1.8, false);
    var item = new Observation.Target(3, target, 8.4, 1, 1.4, 8.6, 1.25, 1.6, false);
    assertFalse(visibility.entity(behind));
    assertFalse(visibility.entity(item));
    for (int y = 0; y < 16; y++)
      for (int z = 0; z < 16; z++) terrain.block(new BlockPos(4, y, z), 0);
    terrain.block(new BlockPos(2, 1, 1), 0);
    assertTrue(visibility.entity(behind));
    assertTrue(visibility.entity(item));
    assertFalse(visibility.entity(new Observation.Target(4, target, 100, 1, 1, 101, 3, 2, false)));
  }

  @Test
  void clippedSkyRaysAgreeWithFullTraversalAtWallsAndCorners() {
    ChunkPrivacy optimized = privacy(), baseline = privacy();
    optimized.mask(column(), 0);
    baseline.mask(column(), 0);
    optimized.source =
        new Observation(
            UUID.randomUUID(),
            UUID.randomUUID(),
            1.5,
            1.62,
            1.5,
            3,
            0,
            256,
            16,
            false,
            1,
            Map.of(),
            Map.of());
    for (int x = 0; x < 16; x += 3)
      for (int z = 0; z < 16; z += 3)
        for (int y = 0; y < 96; y += 7)
          assertEquals(
              baseline.visible(new BlockPos(x, y, z)),
              optimized.visible(new BlockPos(x, y, z)),
              "at " + x + "," + y + "," + z);
  }

  private static PacketEventsAPI<?> previous;
  private static final ClientVersion VERSION = ClientVersion.V_1_21_11;

  @BeforeAll
  static void api() {
    previous = PacketEvents.getAPI();
    PacketEventsAPI<?> api = mock(PacketEventsAPI.class);
    ServerManager server = mock(ServerManager.class);
    when(api.getServerManager()).thenReturn(server);
    when(server.getVersion()).thenReturn(ServerVersion.V_1_21_11);
    when(api.getLogManager()).thenReturn(mock(LogManager.class));
    when(api.getSettings()).thenReturn(new PacketEventsSettings());
    PacketEvents.setAPI(api);
  }

  @AfterAll
  static void restore() {
    PacketEvents.setAPI(previous);
  }

  private int id(StateType type) {
    return WrappedBlockState.getDefaultState(VERSION, type).getGlobalId();
  }

  private Column column() {
    BaseChunk section = new Chunk_v1_18(VERSION);
    section.set(0, 0, 0, 0);
    for (int y = 0; y < 16; y++)
      for (int z = 0; z < 16; z++) section.set(4, y, z, id(StateTypes.STONE));
    section.set(2, 1, 1, id(StateTypes.GOLD_BLOCK));
    section.set(9, 1, 1, id(StateTypes.DIAMOND_ORE));
    TileEntity tile = new TileEntity((byte) 0x91, (short) 1, 1, new NBTCompound());
    return new Column(0, 0, true, new BaseChunk[] {section}, new TileEntity[] {tile});
  }

  private ChunkPrivacy privacy() {
    ChunkPrivacy p = new ChunkPrivacy(value -> value != 0);
    p.camera(1.5, 1.62, 1.5, 3);
    return p;
  }

  @Test
  void masksInitialHiddenStatesAndNbtWithoutMutatingSourceAndRebuildsPalette() {
    ChunkPrivacy privacy = privacy();
    Column source = column();
    Column masked = privacy.mask(source, 0);
    assertEquals(id(StateTypes.STONE), masked.getChunks()[0].getBlockId(9, 1, 1));
    assertEquals(id(StateTypes.GOLD_BLOCK), masked.getChunks()[0].getBlockId(2, 1, 1));
    assertEquals(0, masked.getTileEntities().length);
    assertTrue(masked.getHeightmaps().isEmpty());
    assertEquals(id(StateTypes.DIAMOND_ORE), source.getChunks()[0].getBlockId(9, 1, 1));
    assertEquals(1, source.getTileEntities().length);
    var palette = ((Chunk_v1_18) masked.getChunks()[0]).getChunkData().palette;
    for (int i = 0; i < palette.size(); i++)
      assertNotEquals(id(StateTypes.DIAMOND_ORE), palette.idToState(i));
  }

  @Test
  void initialHiddenAirIsAlsoMaskedAndUnknownCameraFailsClosed() {
    ChunkPrivacy privacy = privacy();
    Column masked = privacy.mask(column(), 0);
    assertEquals(id(StateTypes.STONE), masked.getChunks()[0].getBlockId(8, 1, 1));
    Column unready = new ChunkPrivacy().mask(column(), 0);
    assertEquals(id(StateTypes.STONE), unready.getChunks()[0].getBlockId(2, 1, 1));
  }

  @Test
  void lightUpdatesDoNotExposeHiddenCellsEvenAfterPreviouslyRevealed() {
    ChunkPrivacy privacy = privacy();
    privacy.mask(column(), 0);
    byte[][] values = {new byte[2048]};
    Arrays.fill(values[0], (byte) 0xff);
    BitSet mask = new BitSet();
    mask.set(1);
    privacy.light(
        0, 0, new LightData(false, mask, mask, new BitSet(), new BitSet(), 1, 1, values, values));
    privacy.delivered(new BlockPos(9, 1, 1));
    byte[] block = privacy.filteredLight(0, 0).getBlockLightArray()[1];
    int visible = (1 << 8) | (1 << 4) | 2, hidden = (1 << 8) | (1 << 4) | 9;
    assertEquals(15, (block[visible >> 1] >> ((visible & 1) * 4)) & 15);
    assertEquals(0, (block[hidden >> 1] >> ((hidden & 1) * 4)) & 15);
  }

  @Test
  void openingWallRestoresNewestStateAndInitialTileWithoutLeakingThroughWall() {
    ViewerState state =
        new ViewerState(UUID.randomUUID(), 256, new ChunkPrivacy(value -> value != 0));
    state.terrain.camera(1.5, 1.62, 1.5, 3);
    state.terrain.mask(column(), 0);
    User user = mock(User.class);
    World world = mock(World.class);
    Visibility wall =
        new Visibility(world, new Location(world, 1.5, 1.62, 1.5), (x, y, z) -> x == 4);
    state.terrain.recover(state, wall, 8192, System.nanoTime() + 5_000_000_000L, user, false);
    verify(user, never())
        .sendPacketSilently(
            argThat(
                p ->
                    p instanceof WrapperPlayServerMultiBlockChange b
                        && Arrays.stream(b.getBlocks()).anyMatch(v -> v.getX() == 9)));
    clearInvocations(user);
    for (int y = 0; y < 16; y++)
      for (int z = 0; z < 16; z++) state.terrain.block(new BlockPos(4, y, z), 0);
    BlockPos changed = new BlockPos(8, 1, 1);
    state.terrain.block(changed, id(StateTypes.EMERALD_BLOCK));
    state.queue(
        changed,
        new ViewerState.Update(
            new WrapperPlayServerBlockChange(new Vector3i(8, 1, 1), id(StateTypes.EMERALD_BLOCK)),
            null));
    Visibility open =
        new Visibility(world, new Location(world, 1.5, 1.62, 1.5), (x, y, z) -> false);
    state.terrain.recover(state, open, 8192, System.nanoTime() + 5_000_000_000L, user, false);
    verify(user)
        .sendPacketSilently(
            argThat(
                p ->
                    p instanceof WrapperPlayServerMultiBlockChange b
                        && Arrays.stream(b.getBlocks())
                            .anyMatch(
                                v ->
                                    v.getX() == 8
                                        && v.getY() == 1
                                        && v.getZ() == 1
                                        && v.getBlockId() == id(StateTypes.EMERALD_BLOCK))));
    verify(user)
        .sendPacketSilently(
            argThat(
                p ->
                    p instanceof WrapperPlayServerBlockEntityData b
                        && b.getPosition().getX() == 9));
    assertFalse(state.pending.contains(changed));
    state.resetDimension();
    assertEquals(0, state.terrain.size());
  }

  @Test
  void changedNeighbourPrioritizesAnInitialHiddenBlockWithinSmallRecoveryBudget() {
    ViewerState state =
        new ViewerState(UUID.randomUUID(), 256, new ChunkPrivacy(value -> value != 0));
    state.terrain.camera(1.5, 1.62, 1.5, 3);
    state.terrain.mask(column(), 0);
    for (int y = 0; y < 16; y++)
      for (int z = 0; z < 16; z++) state.terrain.block(new BlockPos(4, y, z), 0);
    // A hole immediately next to the target must promote it ahead of the full-column scan.
    state.terrain.block(new BlockPos(8, 1, 1), 0);
    User user = mock(User.class);
    World world = mock(World.class);
    Visibility open =
        new Visibility(world, new Location(world, 1.5, 1.62, 1.5), (x, y, z) -> false);
    state.terrain.recover(state, open, 64, System.nanoTime() + 5_000_000_000L, user, false);
    verify(user)
        .sendPacketSilently(
            argThat(
                p ->
                    p instanceof WrapperPlayServerMultiBlockChange b
                        && Arrays.stream(b.getBlocks())
                            .anyMatch(
                                v ->
                                    v.getX() == 9
                                        && v.getY() == 1
                                        && v.getZ() == 1
                                        && v.getBlockId() == id(StateTypes.DIAMOND_ORE))));
  }

  @Test
  void unloadDropsTerrainAndLightAndWorldResetDropsCamera() {
    ChunkPrivacy privacy = privacy();
    privacy.mask(column(), 0);
    privacy.unload(BlockPos.chunkKey(0, 0));
    assertNull(privacy.filteredLight(0, 0));
    privacy.mask(column(), 0);
    privacy.clear();
    Column masked = privacy.mask(column(), 0);
    assertEquals(id(StateTypes.STONE), masked.getChunks()[0].getBlockId(2, 1, 1));
  }
}
