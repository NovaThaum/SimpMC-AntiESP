package cn.simpmc.antiesp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class EntityIndexTest {
  @Test
  void refreshStillCapturesInvisibilityWithoutReadingUnusedGeometry() {
    Entity entity = mock(Entity.class);
    World world = mock(World.class);
    UUID id = UUID.randomUUID();
    when(entity.getUniqueId()).thenReturn(id);
    when(entity.getWorld()).thenReturn(world);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(entity.getLocation()).thenReturn(new Location(world, 10, 64, -4));
    when(entity.getEntityId()).thenReturn(12);
    when(entity.isValid()).thenReturn(true);
    EntityIndex index = new EntityIndex();
    index.update(entity);
    assertFalse(index.byId.get(12).forcedHidden());
    when(entity.isInvisible()).thenReturn(true);
    index.refresh();
    assertTrue(index.byUuid.get(id).forcedHidden());
    assertTrue(
        index.particleMayBelongToHidden(
            UUID.randomUUID(), world.getUID(), 10, 64.1, -4, 0, 0, 0, Set.of()));
    assertFalse(
        index.particleMayBelongToHidden(
            UUID.randomUUID(), UUID.randomUUID(), 10, 64.1, -4, 0, 0, 0, Set.of()));
    when(entity.getEntityId()).thenReturn(13);
    index.updateNpc(entity);
    assertNull(index.byId.get(12));
    assertTrue(index.byId.get(13).npc());
    verify(entity, never()).getBoundingBox();
  }

  @Test
  void markerHologramTextAndHelmetStayVisibleButBareInvisibleStandDoesNot() {
    ArmorStand stand = mock(ArmorStand.class);
    World world = mock(World.class);
    when(stand.getUniqueId()).thenReturn(UUID.randomUUID());
    when(stand.getWorld()).thenReturn(world);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(stand.getLocation()).thenReturn(new Location(world, 0, 64, 0));
    when(stand.getEntityId()).thenReturn(20);
    when(stand.isInvisible()).thenReturn(true);
    when(stand.isMarker()).thenReturn(true);
    when(stand.isCustomNameVisible()).thenReturn(true);
    when(stand.customName()).thenReturn(Component.text("钻石资源点"));
    EntityIndex index = new EntityIndex();
    index.update(stand);
    assertTrue(index.byId.get(20).presentation());
    assertFalse(index.byId.get(20).forcedHidden());

    when(stand.customName()).thenReturn(null);
    when(stand.isCustomNameVisible()).thenReturn(false);
    EntityEquipment equipment = mock(EntityEquipment.class);
    when(stand.getEquipment()).thenReturn(equipment);
    ItemStack helmet = mock(ItemStack.class);
    when(helmet.getType()).thenReturn(Material.DIAMOND_BLOCK);
    when(equipment.getHelmet()).thenReturn(helmet);
    index.update(stand);
    assertTrue(index.byId.get(20).presentation());
    assertFalse(index.byId.get(20).forcedHidden());

    when(equipment.getHelmet()).thenReturn(null);
    index.update(stand);
    assertFalse(index.byId.get(20).presentation());
    assertTrue(index.byId.get(20).forcedHidden());
    when(stand.isMarker()).thenReturn(false);
    when(stand.customName()).thenReturn(Component.text("Invisible target"));
    when(stand.isCustomNameVisible()).thenReturn(true);
    index.update(stand);
    assertTrue(index.byId.get(20).forcedHidden());
  }
}
