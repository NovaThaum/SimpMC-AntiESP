package cn.simpmc.antiesp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.bukkit.*;
import org.junit.jupiter.api.Test;

class ObservationTest {
  @Test
  void unknownColumnsFailClosedAndOutsideWorldHeightDoesNotOcclude() {
    Observation frame =
        new Observation(
            UUID.randomUUID(),
            UUID.randomUUID(),
            0,
            80,
            0,
            3,
            -64,
            320,
            90,
            false,
            1,
            Map.of(),
            Map.of());
    assertTrue(frame.opaque(1, 80, 1));
    assertFalse(frame.opaque(1, -65, 1));
    assertFalse(frame.opaque(1, 320, 1));
  }

  @Test
  void negativeCoordinatesReadTheCorrectCapturedColumn() {
    ChunkSnapshot chunk = mock(ChunkSnapshot.class);
    when(chunk.getBlockType(15, 81, 15)).thenReturn(Material.STONE);
    var frame =
        new Observation(
            UUID.randomUUID(),
            UUID.randomUUID(),
            0,
            80,
            0,
            3,
            -64,
            320,
            90,
            false,
            1,
            Map.of(cn.simpmc.antiesp.core.BlockPos.chunkKey(-1, -2), chunk),
            Map.of());
    assertTrue(frame.opaque(-1, 81, -17));
    verify(chunk).getBlockType(15, 81, 15);
  }
}
