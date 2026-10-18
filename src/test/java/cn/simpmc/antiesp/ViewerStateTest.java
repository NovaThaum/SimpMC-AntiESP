package cn.simpmc.antiesp;

import static org.junit.jupiter.api.Assertions.*;

import cn.simpmc.antiesp.core.BlockPos;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ViewerStateTest {
  @Test
  void ownChangeSupportsBlockAndTileFeedbackWithinShortWindow() {
    ViewerState state = new ViewerState(UUID.randomUUID(), 256);
    BlockPos placed = new BlockPos(1, 80, 2);
    state.markKnownChange(placed, 1_000_000_000L);
    assertTrue(state.recentOwnChange(placed, 1_100_000_000L));
    assertTrue(state.recentOwnChange(placed, 1_100_000_001L));
    assertFalse(state.recentOwnChange(new BlockPos(2, 80, 2), 1_100_000_001L));
    state.markKnownChange(placed, 2_000_000_000L);
    assertFalse(state.recentOwnChange(placed, 2_300_000_001L));
  }

  @Test
  void knownChangesStayBoundedAndAreClearedOnDimensionReset() {
    ViewerState state = new ViewerState(UUID.randomUUID(), 256);
    for (int i = 0; i < 100; i++) state.markKnownChange(new BlockPos(i, 80, 0), 1_000_000_000L);
    assertEquals(64, state.knownChanges.size());
    state.expireKnownChanges(1_300_000_001L);
    assertTrue(state.knownChanges.isEmpty());
    state.markKnownChange(new BlockPos(1, 80, 2), 2_000_000_000L);
    state.resetDimension();
    assertTrue(state.knownChanges.isEmpty());
  }

  @Test
  void hiddenUpdatesRestUntilEyeOrWorldChanges() {
    ViewerState state = new ViewerState(UUID.randomUUID(), 256);
    BlockPos position = new BlockPos(8, 80, 8);
    ViewerState.Update update = new ViewerState.Update(null, null);
    state.updateEye(.5, 81.62, .5);
    state.queue(position, update);
    assertEquals(1, state.pendingChecksRemaining);
    assertNotNull(state.pending.poll());
    state.pendingChecksRemaining--;
    state.requeue(position, update);
    assertEquals(0, state.pendingChecksRemaining);
    state.updateEye(.5, 81.62, .5);
    assertEquals(0, state.pendingChecksRemaining);
    state.updateEye(.6, 81.62, .5);
    assertEquals(1, state.pendingChecksRemaining);
    state.pendingChecksRemaining = 0;
    state.invalidateBlocks();
    assertEquals(1, state.pendingChecksRemaining);
  }
}
