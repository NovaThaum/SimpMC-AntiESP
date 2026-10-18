package cn.simpmc.antiesp.core;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class EntityPolicyTest {
  @Test
  void skippingLosPreservesEveryPolicyCombination() {
    for (boolean invisible : new boolean[] {false, true})
      for (boolean spectator : new boolean[] {false, true})
        for (boolean bypass : new boolean[] {false, true})
          for (boolean occlusion : new boolean[] {false, true}) {
            boolean needed = EntityPolicy.needsLineOfSight(invisible, spectator, bypass, occlusion);
            boolean hiddenLos =
                EntityPolicy.visible(false, invisible, spectator, bypass, occlusion, false);
            boolean visibleLos =
                EntityPolicy.visible(false, invisible, spectator, bypass, occlusion, true);
            assertEquals(hiddenLos != visibleLos, needed);
          }
  }

  @Test
  void invisibleAndSpectatorOverrideEveryBypassAndOcclusionCombination() {
    for (boolean bypass : new boolean[] {false, true})
      for (boolean enabled : new boolean[] {false, true})
        for (boolean los : new boolean[] {false, true}) {
          assertFalse(EntityPolicy.visible(false, true, false, bypass, enabled, los));
          assertFalse(EntityPolicy.visible(false, false, true, bypass, enabled, los));
          assertFalse(EntityPolicy.visible(false, true, true, bypass, enabled, los));
        }
  }

  @Test
  void selfIsNeverRemovedFromItsOwnClient() {
    assertTrue(EntityPolicy.visible(true, true, true, false, true, false));
  }

  @Test
  void normalEntitiesFollowOcclusionAndCanRestore() {
    assertFalse(EntityPolicy.visible(false, false, false, false, true, false));
    assertTrue(EntityPolicy.visible(false, false, false, false, true, true));
    assertTrue(EntityPolicy.visible(false, false, false, true, true, false));
    assertTrue(EntityPolicy.visible(false, false, false, false, false, false));
  }

  @Test
  void invisibleMetadataIsIndependentOfOtherFlagBits() {
    for (int flags = 0; flags < 256; flags++)
      assertEquals((flags & 32) != 0, EntityPolicy.invisibleFlag(flags));
  }
}
