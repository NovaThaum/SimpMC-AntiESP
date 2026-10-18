package cn.simpmc.antiesp.core;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ViewRangeTest {
  @Test
  void smallestAdvertisedRangeWins() {
    assertEquals(6, ViewRange.effective(12, 10, 6).chunks());
    assertEquals(4, ViewRange.effective(4, 10, 20).chunks());
    assertEquals(5, ViewRange.effective(16, 5, 12).chunks());
  }

  @Test
  void unavailableClientOrSendSettingsUseServerRange() {
    assertEquals(10, ViewRange.effective(10, -1, 0).chunks());
    assertEquals(2, ViewRange.effective(10, 8, 1).chunks());
  }

  @Test
  void exactHorizontalBoundaryAndDiagonalAreConsistent() {
    var range = ViewRange.effective(10, 10, 4);
    assertTrue(range.contains(-.5, -.5, 63.5, -.5));
    assertFalse(range.contains(-.5, -.5, 63.50001, -.5));
    assertTrue(range.contains(0, 0, 40, 40));
    assertFalse(range.contains(0, 0, 50, 50));
  }

  @Test
  void changingClientAndServerRangeChangesTheBoundary() {
    assertTrue(ViewRange.effective(12, 12, 12).contains(0, 0, 150, 0));
    assertFalse(ViewRange.effective(12, 12, 4).contains(0, 0, 150, 0));
    assertFalse(ViewRange.effective(6, 6, 12).contains(0, 0, 150, 0));
    assertTrue(ViewRange.effective(12, 12, 12).contains(0, 0, 0, 0));
  }
}
