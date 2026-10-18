package cn.simpmc.antiesp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import cn.simpmc.antiesp.core.EntityPolicy;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

class EntityPolicyTest {
  @Test
  void onlyDisplayEntitiesAreSafeWhenNoBukkitRecordExists() {
    assertTrue(EntityPolicy.safeUnknownPresentation(type("text_display")));
    assertTrue(EntityPolicy.safeUnknownPresentation(type("item_display")));
    assertTrue(EntityPolicy.safeUnknownPresentation(type("block_display")));
    assertFalse(EntityPolicy.safeUnknownPresentation(type("armor_stand")));
    assertTrue(EntityPolicy.armorStand(type("armor_stand")));
    assertFalse(EntityPolicy.armorStand(type("text_display")));
    assertFalse(EntityPolicy.safeUnknownPresentation(type("player")));
    assertFalse(EntityPolicy.safeUnknownPresentation(type("zombie")));
    assertFalse(EntityPolicy.safeUnknownPresentation(null));
  }

  private static EntityType type(String name) {
    EntityType type = mock(EntityType.class);
    when(type.getName()).thenReturn(new ResourceLocation("minecraft:" + name));
    return type;
  }
}
