package cn.simpmc.antiesp;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.*;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;

/** Live entity handles are main-thread-only; packet threads only see immutable Info records. */
final class EntityIndex {
  private final Map<UUID, Entity> loaded = new HashMap<>();
  private final Set<UUID> npcs = new HashSet<>();
  final Map<Integer, Info> byId = new ConcurrentHashMap<>();
  final Map<UUID, Info> byUuid = new ConcurrentHashMap<>();
  private final Map<UUID, Info> forcedHidden = new ConcurrentHashMap<>();

  void initialize() {
    for (World world : Bukkit.getWorlds()) for (Entity entity : world.getEntities()) update(entity);
  }

  void update(Entity entity) {
    Info old = byUuid.get(entity.getUniqueId());
    if (old != null && old.id() != entity.getEntityId()) byId.remove(old.id());
    loaded.put(entity.getUniqueId(), entity);
    publish(
        entity,
        entity.isInvisible(),
        entity instanceof Player p && p.getGameMode() == GameMode.SPECTATOR);
  }

  void updateNpc(Entity entity) {
    npcs.add(entity.getUniqueId());
    update(entity);
  }

  void removeNpc(UUID id) {
    npcs.remove(id);
    Entity target = loaded.get(id);
    if (target != null && !target.isValid()) remove(target);
    else if (target != null) update(target);
  }

  void publish(Entity entity, boolean invisible, boolean spectator) {
    boolean presentation = presentationArmorStand(entity, invisible);
    boolean forced = (invisible && !presentation) || spectator;
    boolean captureLocation = forced || entity instanceof Player;
    Location location = captureLocation ? entity.getLocation() : null;
    Info info =
        new Info(
            entity.getEntityId(),
            entity.getUniqueId(),
            entity.getWorld().getUID(),
            entity instanceof Player,
            npcs.contains(entity.getUniqueId()),
            invisible,
            spectator,
            presentation,
            captureLocation ? location.getX() : Double.NaN,
            captureLocation ? location.getY() : Double.NaN,
            captureLocation ? location.getZ() : Double.NaN);
    byId.put(info.id(), info);
    byUuid.put(info.uuid(), info);
    if (info.forcedHidden()) forcedHidden.put(info.uuid(), info);
    else forcedHidden.remove(info.uuid());
  }

  void remove(Entity entity) {
    npcs.remove(entity.getUniqueId());
    loaded.remove(entity.getUniqueId());
    byId.remove(entity.getEntityId());
    byUuid.remove(entity.getUniqueId());
    forcedHidden.remove(entity.getUniqueId());
  }

  boolean particleMayBelongToHidden(
      UUID viewer,
      UUID world,
      double x,
      double y,
      double z,
      double spreadX,
      double spreadY,
      double spreadZ,
      Set<Integer> packetInvisible) {
    for (Info info : forcedHidden.values()) {
      if (particleOverlaps(viewer, world, x, y, z, spreadX, spreadY, spreadZ, info)) return true;
    }
    for (int id : packetInvisible) {
      Info info = byId.get(id);
      if (info != null && particleOverlaps(viewer, world, x, y, z, spreadX, spreadY, spreadZ, info))
        return true;
    }
    return false;
  }

  private static boolean particleOverlaps(
      UUID viewer,
      UUID world,
      double x,
      double y,
      double z,
      double spreadX,
      double spreadY,
      double spreadZ,
      Info info) {
    return !viewer.equals(info.uuid())
        && world.equals(info.world())
        && ParticlePrivacy.overlapsHiddenEntity(
            x, y, z, spreadX, spreadY, spreadZ, info.x(), info.y(), info.z());
  }

  void refresh() {
    for (Entity entity : List.copyOf(loaded.values())) {
      if (!entity.isValid()) {
        if (!npcs.contains(entity.getUniqueId()) && !(entity instanceof Player)) remove(entity);
        continue;
      }
      Info old = byUuid.get(entity.getUniqueId());
      boolean invisible = entity.isInvisible();
      // Ordinary visible mobs are never subject to player LOS filtering. Keep their UUID/ID
      // entry stable, but still inspect invisibility so a plugin-side toggle is caught next tick.
      if (!(entity instanceof Player)
          && !npcs.contains(entity.getUniqueId())
          && !invisible
          && (old == null || !old.forcedHidden())) continue;
      publish(
          entity, invisible, entity instanceof Player p && p.getGameMode() == GameMode.SPECTATOR);
    }
  }

  Entity entity(UUID id) {
    return loaded.get(id);
  }

  List<Entity> forcedHidden() {
    return loaded.values().stream()
        .filter(
            e -> {
              Info info = byUuid.get(e.getUniqueId());
              return info != null && info.forcedHidden();
            })
        .toList();
  }

  /** A marker with visible text or a helmet is a hologram, not an ESP target. */
  private static boolean presentationArmorStand(Entity entity, boolean invisible) {
    if (!invisible
        || !(entity instanceof ArmorStand stand)
        || stand.isVisible()
        || !stand.isMarker()
        || stand.hasGravity()) return false;
    if (stand.isCustomNameVisible() && stand.customName() != null) return true;
    EntityEquipment equipment = stand.getEquipment();
    ItemStack helmet = equipment == null ? null : equipment.getHelmet();
    return helmet != null && helmet.getType() != Material.AIR;
  }

  record Info(
      int id,
      UUID uuid,
      UUID world,
      boolean player,
      boolean npc,
      boolean invisible,
      boolean spectator,
      boolean presentation,
      double x,
      double y,
      double z) {
    boolean privacyInvisible() {
      return invisible && !presentation;
    }

    boolean forcedHidden() {
      return privacyInvisible() || spectator;
    }
  }
}
