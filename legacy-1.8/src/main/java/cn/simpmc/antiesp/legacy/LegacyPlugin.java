package cn.simpmc.antiesp.legacy;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.v1_8_R3.AxisAlignedBB;
import net.minecraft.server.v1_8_R3.EntityPlayer;
import net.minecraft.server.v1_8_R3.EntityTrackerEntry;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.v1_8_R3.CraftWorld;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftEntity;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;

public final class LegacyPlugin extends JavaPlugin implements Listener {
  final Map<UUID, Connection> connections = new ConcurrentHashMap<UUID, Connection>();
  private LegacyFilter filter;
  boolean[] opacity;
  int checks, budget, limit, tileLimit;

  @Override
  public void onEnable() {
    if (!Bukkit.getServer().getClass().getPackage().getName().endsWith("v1_8_R3")) {
      getLogger().severe("This artifact requires Spigot 1.8.8 / v1_8_R3.");
      Bukkit.getPluginManager().disablePlugin(this);
      return;
    }
    saveDefaultConfig();
    checks = Math.max(256, Math.min(65536, getConfig().getInt("blocks.checks-per-tick", 8192)));
    budget =
        Math.max(
            100, Math.min(10000, getConfig().getInt("blocks.max-work-micros-per-player", 1500)));
    limit = Math.max(16, Math.min(4096, getConfig().getInt("blocks.max-chunks-per-player", 512)));
    tileLimit =
        Math.max(
            256, Math.min(65536, getConfig().getInt("blocks.max-pending-tiles-per-player", 8192)));
    opacity = new boolean[4096];
    Arrays.fill(opacity, true);
    for (Material m : Material.values())
      if (m.isBlock() && m.getId() < 4096) opacity[m.getId()] = m.isOccluding();
    filter = new LegacyFilter(this);
    PacketEvents.getAPI().getEventManager().registerListener(filter);
    Bukkit.getPluginManager().registerEvents(this, this);
    for (Player p : Bukkit.getOnlinePlayers()) connection(p.getUniqueId());
    Bukkit.getScheduler().runTaskTimer(this, this::tick, 1, 1);
    getLogger().info("1.8.8 entity LOS, initial chunks and hidden block updates protected.");
  }

  Connection connection(UUID uuid) {
    return connections.computeIfAbsent(
        uuid, k -> new Connection(new Terrain(opacity, limit, tileLimit)));
  }

  @EventHandler
  public void join(PlayerJoinEvent e) {
    connection(e.getPlayer().getUniqueId());
  }

  @EventHandler
  public void quit(PlayerQuitEvent e) {
    connections.remove(e.getPlayer().getUniqueId());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void teleport(PlayerTeleportEvent e) {
    Connection c = connection(e.getPlayer().getUniqueId());
    synchronized (c) {
      c.ready = false;
      c.allowed.clear();
      if (e.getFrom().getWorld() != e.getTo().getWorld()) c.terrain.clear();
    }
  }

  private void tick() {
    for (Player p : Bukkit.getOnlinePlayers()) {
      Connection c = connection(p.getUniqueId());
      try {
        synchronized (c) {
          if (c.failed) {
            p.kickPlayer("AntiESP 同步异常或队列超限，请重新连接。");
            continue;
          }
          User user = PacketEvents.getAPI().getPlayerManager().getUser(p);
          if (user == null) continue;
          if (c.world != null && !c.world.equals(p.getWorld().getUID())) {
            c.terrain.clear();
            c.allowed.clear();
          }
          c.world = p.getWorld().getUID();
          Location eye = p.getEyeLocation();
          c.terrain.camera(
              eye.getX(),
              eye.getY(),
              eye.getZ(),
              Math.min(Bukkit.getViewDistance(), c.clientRange));
          Set<Integer> next = new HashSet<Integer>();
          next.add(p.getEntityId());
          Map<Integer, Entity> targets = new HashMap<Integer, Entity>();
          for (Entity entity : p.getWorld().getEntities()) {
            if (entity == p) continue;
            targets.put(entity.getEntityId(), entity);
            if (visible(p, eye, entity, c)) next.add(entity.getEntityId());
          }
          Set<Integer> previous = c.allowed;
          c.allowed = next;
          c.ready = true;
          for (int id : previous)
            if (id != p.getEntityId() && !next.contains(id))
              user.sendPacketSilently(new WrapperPlayServerDestroyEntities(id));
          EntityPlayer observer = ((CraftPlayer) p).getHandle();
          for (int id : next)
            if (id != p.getEntityId() && (c.suppressed.remove(id) || !previous.contains(id))) {
              Entity target = targets.get(id);
              if (target == null) continue;
              EntityTrackerEntry tracker =
                  ((CraftWorld) p.getWorld()).getHandle().getTracker().trackedEntities.get(id);
              if (tracker != null) {
                tracker.clear(observer);
                tracker.updatePlayer(observer);
              }
            }
          c.suppressed.retainAll(targets.keySet());
          c.terrain.recover(
              packet -> user.sendPacketSilently(packet),
              checks,
              System.nanoTime() + budget * 1000L);
        }
      } catch (Exception ex) {
        c.failed = true;
        getLogger()
            .log(
                java.util.logging.Level.SEVERE,
                "Legacy privacy failed; closing affected connection",
                ex);
        p.kickPlayer("AntiESP 同步异常，请重新连接。");
      }
    }
  }

  private boolean visible(Player viewer, Location eye, Entity target, Connection c) {
    net.minecraft.server.v1_8_R3.Entity handle = ((CraftEntity) target).getHandle();
    if (handle.isInvisible()
        || target instanceof Player && ((Player) target).getGameMode() == GameMode.SPECTATOR)
      return false;
    if (target instanceof Player && !viewer.canSee((Player) target)) return false;
    Location loc = target.getLocation();
    int distance = c.terrain.range * 16;
    if (Math.abs(loc.getX() - eye.getX()) > distance
        || Math.abs(loc.getZ() - eye.getZ()) > distance) return false;
    if (!c.terrain.chunks.containsKey(Terrain.key(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)))
      return false;
    AxisAlignedBB box = handle.getBoundingBox();
    VoxelRay.Occlusion grid =
        (x, y, z) -> {
          if (y < 0 || y > 255) return false;
          World w = viewer.getWorld();
          if (!w.isChunkLoaded(x >> 4, z >> 4)) return true;
          int id = w.getBlockAt(x, y, z).getTypeId();
          return id < 0 || id >= opacity.length || opacity[id];
        };
    for (int ix = 0; ix < 3; ix++)
      for (int iy = 0; iy < 5; iy++)
        for (int iz = 0; iz < 3; iz++) {
          double x = box.a + (box.d - box.a) * ix / 2.0,
              y = box.b + (box.e - box.b) * iy / 4.0,
              z = box.c + (box.f - box.c) * iz / 2.0;
          if (VoxelRay.clear(eye.getX(), eye.getY(), eye.getZ(), x, y, z, false, grid)) return true;
        }
    return false;
  }

  @Override
  public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
    sender.sendMessage(
        "AntiESP 1.8.8 active; connections="
            + connections.size()
            + "; checks="
            + checks
            + "; budget="
            + budget
            + "us/player/tick");
    return true;
  }

  @Override
  public void onDisable() {
    Bukkit.getScheduler().cancelTasks(this);
    if (filter == null) return;
    PacketEvents.getAPI().getEventManager().unregisterListener(filter);
    // A client must not retain a permanently masked world after plugin removal.
    for (Player p : Bukkit.getOnlinePlayers()) p.kickPlayer("AntiESP 已停止，请重新连接以同步世界。");
    connections.clear();
  }

  static final class Connection {
    final Terrain terrain;
    Set<Integer> allowed = new HashSet<Integer>();
    final Set<Integer> suppressed = new HashSet<Integer>();
    UUID world;
    boolean ready, failed;
    int clientRange = 2;

    Connection(Terrain terrain) {
      this.terrain = terrain;
    }
  }
}
