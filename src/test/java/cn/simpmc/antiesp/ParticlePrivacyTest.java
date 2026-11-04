package cn.simpmc.antiesp;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ParticlePrivacyTest {
  @Test
  void catchesSprintingDustAtTheFeetAndPotionParticlesAroundTheBody() {
    assertTrue(ParticlePrivacy.overlapsHiddenEntity(12.3, 64.05, -7.6, 0, 0, 0, 12, 64, -8));
    assertTrue(ParticlePrivacy.overlapsHiddenEntity(12, 65.8, -8, 0.1, 0.4, 0.1, 12, 64, -8));
  }

  @Test
  void leavesDistantEffectsAloneAndIncludesParticleSpread() {
    assertFalse(ParticlePrivacy.overlapsHiddenEntity(20, 64, -8, 0, 0, 0, 12, 64, -8));
    assertTrue(ParticlePrivacy.overlapsHiddenEntity(15, 64, -8, 2.5, 0, 0, 12, 64, -8));
  }
}
