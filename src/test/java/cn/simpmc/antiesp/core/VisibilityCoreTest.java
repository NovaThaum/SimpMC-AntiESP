package cn.simpmc.antiesp.core;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class VisibilityCoreTest {
  @Test
  void solidWallBlocksPlayerEvenAtCloseRange() {
    assertFalse(VoxelRay.clear(.5, 1.5, .5, 2.5, 1.5, .5, false, (x, y, z) -> x == 1));
  }

  @Test
  void targetBlockItselfDoesNotHideItsVisibleFace() {
    assertTrue(VoxelRay.clear(.5, 1.5, .5, 1.5, 1.5, .5, true, (x, y, z) -> x == 1));
    assertFalse(VoxelRay.clear(.5, 1.5, .5, 1.5, 1.5, .5, false, (x, y, z) -> x == 1));
  }

  @Test
  void worksAcrossNegativeCoordinatesAndZeroAxes() {
    assertFalse(VoxelRay.clear(-.5, 0, -.5, -4.5, 0, -.5, false, (x, y, z) -> x == -3));
    assertTrue(VoxelRay.clear(-.5, 0, -.5, -4.5, 0, -.5, false, (x, y, z) -> false));
  }

  @Test
  void exactNegativeBoundaryChecksImmediatelyAdjacentCell() {
    assertFalse(VoxelRay.clear(0, 1, 0, -2, 1, 0, false, (x, y, z) -> x == -1));
  }

  @Test
  void raysTouchingCornersDoNotTreatSideCellAsFullObstruction() {
    assertTrue(VoxelRay.clear(.5, .5, .5, 2.5, 2.5, .5, false, (x, y, z) -> x == 1 && y == 0));
  }

  @Test
  void rejectsNonFiniteInputsAndExcessivelyLongRays() {
    assertFalse(VoxelRay.clear(Double.NaN, 0, 0, 1, 1, 1, false, (x, y, z) -> false));
    assertFalse(VoxelRay.clear(0, 0, 0, 10000, 0, 0, false, (x, y, z) -> false));
  }

  @Test
  void latestUpdateWinsAndHiddenRetryDoesNotStarveOtherPositions() {
    var q = new PendingUpdates<Integer>(2);
    var a = new BlockPos(0, 0, 0);
    var b = new BlockPos(1, 0, 0);
    assertTrue(q.merge(a, 1, (o, n) -> n));
    assertTrue(q.merge(b, 2, (o, n) -> n));
    assertTrue(q.merge(a, 3, (o, n) -> n));
    assertFalse(q.merge(new BlockPos(2, 0, 0), 4, (o, n) -> n));
    var first = q.poll();
    assertEquals(3, first.getValue());
    q.merge(first.getKey(), first.getValue(), (o, n) -> n);
    assertEquals(b, q.poll().getKey());
  }

  @Test
  void unloadingChunkRemovesOnlyItsOwnPendingState() {
    var q = new PendingUpdates<Integer>(3);
    q.merge(new BlockPos(-1, -64, -1), 1, (o, n) -> n);
    q.merge(new BlockPos(0, 10, 0), 2, (o, n) -> n);
    q.removeChunk(BlockPos.chunkKey(-1, -1));
    assertEquals(1, q.size());
    assertEquals(2, q.poll().getValue());
  }

  @Test
  void directDeliveryDropsOlderQueuedStateAtSamePosition() {
    var q = new PendingUpdates<Integer>(3);
    var position = new BlockPos(4, 80, 5);
    q.merge(position, 1, (oldValue, newValue) -> newValue);
    assertEquals(1, q.remove(position));
    assertFalse(q.contains(position));
    assertNull(q.poll());
  }
}
