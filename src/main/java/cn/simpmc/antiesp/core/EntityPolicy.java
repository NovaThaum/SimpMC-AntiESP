package cn.simpmc.antiesp.core;

import com.github.retrooper.packetevents.protocol.entity.type.EntityType;

/** Mandatory privacy rules precede optional occlusion/bypass settings. */
public final class EntityPolicy {
  private EntityPolicy() {}

  public static boolean needsLineOfSight(
      boolean invisible, boolean spectator, boolean bypass, boolean playerOcclusion) {
    return !invisible && !spectator && !bypass && playerOcclusion;
  }

  public static boolean visible(
      boolean self,
      boolean invisible,
      boolean spectator,
      boolean bypass,
      boolean playerOcclusion,
      boolean hasLineOfSight) {
    if (self) return true;
    if (invisible || spectator) return false;
    return bypass || !playerOcclusion || hasLineOfSight;
  }

  public static boolean invisibleFlag(int flags) {
    return (flags & 0x20) != 0;
  }

  /**
   * Display entities are presentation-only objects used by hologram plugins. Paper normally
   * indexes them before their spawn packet, but packet-only hologram implementations do not have
   * a Bukkit handle for the index. Allow only the explicit display family in that narrow case;
   * unknown living entities, armor stands and players remain fail-closed.
   */
  public static boolean safeUnknownPresentation(EntityType type) {
    if (type == null || type.getName() == null) return false;
    if (!"minecraft".equals(type.getName().getNamespace())) return false;
    return switch (type.getName().getKey()) {
      case "text_display", "item_display", "block_display" -> true;
      default -> false;
    };
  }

  public static boolean armorStand(EntityType type) {
    return type != null && type.getName() != null
        && "minecraft".equals(type.getName().getNamespace())
        && "armor_stand".equals(type.getName().getKey());
  }
}
