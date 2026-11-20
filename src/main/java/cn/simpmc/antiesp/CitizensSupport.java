package cn.simpmc.antiesp;

import java.lang.reflect.Method;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.plugin.Plugin;

/** Optional API bridge. Every Citizens/Bukkit access runs on the server main thread. */
final class CitizensSupport implements Listener {
  private final AntiEspPlugin plugin;
  private final Plugin citizens;
  private final Method registries, entity, spawned, trait, hiddenFrom, tracker, link, unlink;
  private final Class<?> packetTrait;
  private final Map<UUID, Object> npcs = new HashMap<>();

  private CitizensSupport(AntiEspPlugin plugin, Plugin citizens)
      throws ReflectiveOperationException {
    this.plugin = plugin;
    this.citizens = citizens;
    ClassLoader loader = citizens.getClass().getClassLoader();
    Class<?> api = Class.forName("net.citizensnpcs.api.CitizensAPI", true, loader);
    Class<?> npc = Class.forName("net.citizensnpcs.api.npc.NPC", true, loader);
    packetTrait = Class.forName("net.citizensnpcs.trait.PacketNPC", true, loader);
    Class<?> tracking = Class.forName("net.citizensnpcs.util.EntityPacketTracker", true, loader);
    registries = api.getMethod("getNPCRegistries");
    entity = npc.getMethod("getEntity");
    spawned = npc.getMethod("isSpawned");
    trait = npc.getMethod("getTraitNullable", Class.class);
    hiddenFrom = npc.getMethod("isHiddenFrom", Player.class);
    tracker = packetTrait.getMethod("getPacketTracker");
    link = tracking.getMethod("link", Player.class);
    unlink = tracking.getMethod("unlink", Player.class);
    // Packet NPCs never enter World#getEntities. Capture them before Citizens starts pairing.
    Class<? extends Event> spawnEvent =
        Class.forName("net.citizensnpcs.api.event.NPCSpawnEvent", true, loader)
            .asSubclass(Event.class);
    Method getNpc = spawnEvent.getMethod("getNPC");
    Bukkit.getPluginManager()
        .registerEvent(
            spawnEvent,
            this,
            EventPriority.MONITOR,
            (listener, event) -> {
              try {
                capture(getNpc.invoke(event));
              } catch (ReflectiveOperationException ex) {
                throw new EventException(ex);
              }
            },
            plugin,
            true);
  }

  static CitizensSupport load(AntiEspPlugin plugin) {
    Plugin citizens = Bukkit.getPluginManager().getPlugin("Citizens");
    if (citizens == null || !citizens.isEnabled()) return null;
    try {
      CitizensSupport bridge = new CitizensSupport(plugin, citizens);
      plugin
          .getLogger()
          .info("Citizens NPC support active (" + citizens.getPluginMeta().getVersion() + ")");
      return bridge;
    } catch (ReflectiveOperationException | LinkageError ex) {
      throw new IllegalStateException(
          "Installed Citizens API is incompatible with NPC protection", ex);
    }
  }

  private void capture(Object npc) throws ReflectiveOperationException {
    Entity target = (Entity) entity.invoke(npc);
    if (target == null) return;
    npcs.put(target.getUniqueId(), npc);
    plugin.entities.updateNpc(target);
  }

  void refresh() {
    Set<UUID> previous = new HashSet<>(npcs.keySet());
    npcs.clear();
    try {
      if (citizens.isEnabled())
        for (Object registry : (Iterable<?>) registries.invoke(null))
          for (Object npc : (Iterable<?>) registry) if ((Boolean) spawned.invoke(npc)) capture(npc);
    } catch (ReflectiveOperationException ex) {
      throw new IllegalStateException("Cannot refresh Citizens NPC state", ex);
    }
    previous.removeAll(npcs.keySet());
    for (UUID id : previous) plugin.entities.removeNpc(id);
  }

  /** Paper cannot re-pair a packet NPC: request its own tracker after our hide is released. */
  void restore(Player viewer, Entity target, ViewerState state) {
    Object npc = npcs.get(target.getUniqueId());
    if (npc == null
        || state.observation == null
        || !state.observation.targets().containsKey(target.getEntityId())
        || !viewer.canSee(target)
        || viewer.getWorld() != target.getWorld()
        || !viewer.isChunkSent(
            cn.simpmc.antiesp.core.BlockPos.chunkKey(
                target.getLocation().getBlockX() >> 4, target.getLocation().getBlockZ() >> 4)))
      return;
    try {
      if ((Boolean) hiddenFrom.invoke(npc, viewer)) return;
      Object packet = trait.invoke(npc, packetTrait);
      if (packet == null) return;
      Object tracking = tracker.invoke(packet);
      if (tracking != null) {
        unlink.invoke(tracking, viewer);
        link.invoke(tracking, viewer);
      }
    } catch (ReflectiveOperationException ex) {
      throw new IllegalStateException("Cannot restore Citizens packet NPC", ex);
    }
  }
}
