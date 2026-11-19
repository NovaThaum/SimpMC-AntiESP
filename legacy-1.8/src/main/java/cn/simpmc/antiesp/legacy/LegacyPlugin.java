package cn.simpmc.antiesp.legacy;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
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
  final Map<UUID, Connection> connections = new ConcurrentHashMap<>();
  final Map<UUID, Set<Long>> dirty = new ConcurrentHashMap<>();
  private final Map<UUID, Map<Long, Snapshot>> cache = new HashMap<>();
  private LegacyFilter filter;
  private ExecutorService workers;
  boolean[] opacity;
  int checks, budget, limit, tileLimit;

  @Override
  public void onEnable() {
    if (!Bukkit.getServer().getClass().getPackage().getName().endsWith("v1_8_R3")) {
      getLogger().severe("This artifact requires 1.8.8 / v1_8_R3.");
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
    int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
    workers =
        new ThreadPoolExecutor(
            threads,
            threads,
            0,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1024),
            r -> {
              Thread t = new Thread(r, "AntiESP-visibility");
              t.setDaemon(true);
              return t;
            });
    filter = new LegacyFilter(this);
    PacketEvents.getAPI().getEventManager().registerListener(filter);
    Bukkit.getPluginManager().registerEvents(this, this);
    for (Player p : Bukkit.getOnlinePlayers()) publish(p, p.getEyeLocation());
    Bukkit.getScheduler().runTaskTimer(this, this::tick, 1, 1);
    getLogger()
        .info("1.8.8 async visibility: classify before sending; no distance placeholder sphere.");
  }

  Connection connection(UUID id) {
    return connections.computeIfAbsent(
        id, k -> new Connection(new Terrain(opacity, limit, tileLimit), new SerialWork(workers)));
  }

  @EventHandler
  public void join(PlayerJoinEvent e) {
    publish(e.getPlayer(), e.getPlayer().getEyeLocation());
  }

  @EventHandler
  public void quit(PlayerQuitEvent e) {
    Connection c = connections.remove(e.getPlayer().getUniqueId());
    if (c != null) {
      c.closed = true;
      c.work.close();
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void teleport(PlayerTeleportEvent e) {
    Location eye = e.getTo().clone().add(0, e.getPlayer().getEyeHeight(), 0);
    publish(e.getPlayer(), eye);
  }

  void changed(Connection c, int x, int z) {
    Frame f = c.frame;
    if (f != null)
      dirty.computeIfAbsent(f.world, k -> ConcurrentHashMap.newKeySet()).add(Terrain.key(x, z));
  }

  private void invalidate() {
    for (var entry : dirty.entrySet()) {
      Map<Long, Snapshot> map = cache.get(entry.getKey());
      for (long key : entry.getValue().toArray(Long[]::new)) {
        if (entry.getValue().remove(key) && map != null) map.remove(key);
      }
    }
  }

  private void publish(Player p, Location eye) {
    Connection c = connection(p.getUniqueId());
    World w = eye.getWorld();
    int range = Math.min(Bukkit.getViewDistance(), c.clientRange);
    Map<Long, ChunkSnapshot> snapshots = new HashMap<>();
    Map<Long, Snapshot> saved = cache.computeIfAbsent(w.getUID(), k -> new HashMap<>());
    int cx = eye.getBlockX() >> 4, cz = eye.getBlockZ() >> 4;
    int ceiling = 0;
    for (int dx = -range - 1; dx <= range + 1; dx++)
      for (int dz = -range - 1; dz <= range + 1; dz++) {
        int x = cx + dx, z = cz + dz;
        if (!w.isChunkLoaded(x, z)) continue;
        long key = Terrain.key(x, z);
        Snapshot snapshot = saved.computeIfAbsent(key, k -> snapshot(w.getChunkAt(x, z)));
        snapshots.put(key, snapshot.data());
        ceiling = Math.max(ceiling, snapshot.ceiling());
      }
    Map<Integer, Target> targets = new HashMap<>();
    for (Entity target : w.getEntities()) {
      if (target == p) continue;
      var handle = ((CraftEntity) target).getHandle();
      AxisAlignedBB b = handle.getBoundingBox();
      boolean hidden =
          handle.isInvisible()
              || target instanceof Player other
                  && (other.getGameMode() == GameMode.SPECTATOR || !p.canSee(other));
      targets.put(target.getEntityId(), new Target(b.a, b.b, b.c, b.d, b.e, b.f, hidden));
    }
    c.frame =
        new Frame(
            w.getUID(),
            p.getEntityId(),
            eye.getX(),
            eye.getY(),
            eye.getZ(),
            range,
            ceiling,
            Map.copyOf(snapshots),
            Map.copyOf(targets));
  }

  private static Snapshot snapshot(Chunk chunk) {
    ChunkSnapshot data = chunk.getChunkSnapshot(true, false, false);
    int ceiling = 0;
    for (int x = 0; x < 16; x++)
      for (int z = 0; z < 16; z++) ceiling = Math.max(ceiling, data.getHighestBlockYAt(x, z) + 1);
    return new Snapshot(data, ceiling);
  }

  private record Snapshot(ChunkSnapshot data, int ceiling) {}

  private void tick() {
    invalidate();
    for (Player p : Bukkit.getOnlinePlayers()) {
      Connection c = connection(p.getUniqueId());
      if (c.failed) {
        p.kickPlayer("AntiESP 同步异常或队列超限，请重新连接。");
        continue;
      }
      publish(p, p.getEyeLocation());
      EntityPlayer observer = ((CraftPlayer) p).getHandle();
      Integer id;
      while ((id = c.restore.poll()) != null) {
        EntityTrackerEntry tracker =
            ((CraftWorld) p.getWorld()).getHandle().getTracker().trackedEntities.get(id);
        if (tracker != null) {
          // Hidden entities were already destroyed by the worker. clear() would enqueue
          // another native destroy, which can arrive after the asynchronous spawn.
          tracker.trackedPlayers.remove(observer);
          tracker.updatePlayer(observer);
        }
      }
      User user = PacketEvents.getAPI().getPlayerManager().getUser(p);
      if (user != null && c.scheduled.compareAndSet(false, true)) {
        if (!c.work.submit(
            () -> {
              try {
                if (!c.closed && !c.failed) {
                  refresh(c, user);
                  c.terrain.recover(
                      packet -> user.sendPacketSilently(packet),
                      checks,
                      System.nanoTime() + budget * 1000L);
                }
              } catch (Exception error) {
                fail(c, error);
              } finally {
                c.scheduled.set(false);
              }
            })) {
          c.scheduled.set(false);
          c.failed = true;
        }
      }
    }
    Set<UUID> worlds = new HashSet<>();
    for (Connection c : connections.values()) if (c.frame != null) worlds.add(c.frame.world);
    cache.keySet().retainAll(worlds);
    dirty.keySet().retainAll(worlds);
    for (var entry : cache.entrySet()) {
      Set<Long> retained = new HashSet<>();
      for (Connection c : connections.values()) {
        Frame f = c.frame;
        if (f != null && f.world.equals(entry.getKey())) retained.addAll(f.chunks.keySet());
      }
      entry.getValue().keySet().retainAll(retained);
    }
  }

  void refresh(Connection c, User user) {
    Frame f = c.frame;
    if (f == null) return;
    if (c.world != null && !c.world.equals(f.world)) {
      c.terrain.clear();
      c.allowed.clear();
      c.suppressed.clear();
    }
    c.world = f.world;
    c.terrain.source = f;
    c.terrain.camera(f.x, f.y, f.z, f.range);
    Set<Integer> next = new HashSet<>();
    next.add(f.self);
    for (var entry : f.targets.entrySet()) if (visible(c, entry.getKey())) next.add(entry.getKey());
    Set<Integer> previous = c.allowed;
    c.allowed = next;
    c.ready = true;
    for (int id : previous)
      if (id != f.self && !next.contains(id))
        user.sendPacketSilently(new WrapperPlayServerDestroyEntities(id));
    for (int id : next)
      if (id != f.self && (c.suppressed.remove(id) || !previous.contains(id))) c.restore.add(id);
    c.suppressed.retainAll(f.targets.keySet());
  }

  boolean visible(Connection c, int id) {
    Frame f = c.frame;
    if (f == null) return false;
    if (id == f.self) return true;
    Target b = f.targets.get(id);
    if (b == null || b.hidden) return false;
    double cx = (b.minX + b.maxX) / 2, cz = (b.minZ + b.maxZ) / 2;
    if (Math.abs(cx - f.x) > f.range * 16 || Math.abs(cz - f.z) > f.range * 16) return false;
    if (!c.terrain.chunks.containsKey(
        Terrain.key((int) Math.floor(cx) >> 4, (int) Math.floor(cz) >> 4))) return false;
    for (int ix = 0; ix < 3; ix++)
      for (int iy = 0; iy < 5; iy++)
        for (int iz = 0; iz < 3; iz++) {
          double x = b.minX + (b.maxX - b.minX) * ix / 2,
              y = b.minY + (b.maxY - b.minY) * iy / 4,
              z = b.minZ + (b.maxZ - b.minZ) * iz / 2;
          if (VoxelRay.clear(f.x, f.y, f.z, x, y, z, false, c.terrain::opaque)) return true;
        }
    return false;
  }

  void fail(Connection c, Throwable error) {
    c.failed = true;
    getLogger()
        .log(java.util.logging.Level.SEVERE, "Async privacy failure; connection will close", error);
  }

  @Override
  public boolean onCommand(CommandSender s, Command command, String label, String[] args) {
    long queued = 0;
    for (Connection c : connections.values()) queued += c.pendingBytes.get();
    s.sendMessage(
        "AntiESP async 1.8.8; connections=" + connections.size() + "; queued bytes=" + queued);
    return true;
  }

  @Override
  public void onDisable() {
    Bukkit.getScheduler().cancelTasks(this);
    if (filter == null) return;
    PacketEvents.getAPI().getEventManager().unregisterListener(filter);
    for (Connection c : connections.values()) {
      c.closed = true;
      c.work.close();
    }
    workers.shutdown();
    for (Player p : Bukkit.getOnlinePlayers()) p.kickPlayer("AntiESP 已停止，请重新连接以同步世界。");
    connections.clear();
    cache.clear();
  }

  record Target(
      double minX,
      double minY,
      double minZ,
      double maxX,
      double maxY,
      double maxZ,
      boolean hidden) {}

  record Frame(
      UUID world,
      int self,
      double x,
      double y,
      double z,
      int range,
      int ceiling,
      Map<Long, ChunkSnapshot> chunks,
      Map<Integer, Target> targets) {}

  static final class Connection {
    final Terrain terrain;
    final SerialWork work;
    final java.util.concurrent.atomic.AtomicLong pendingBytes =
        new java.util.concurrent.atomic.AtomicLong();
    final Queue<Integer> restore = new ConcurrentLinkedQueue<>();
    final AtomicBoolean scheduled = new AtomicBoolean();
    volatile Frame frame;
    volatile boolean failed, closed;
    volatile int clientRange = 2;
    Set<Integer> allowed = new HashSet<>();
    final Set<Integer> suppressed = new HashSet<>();
    UUID world;
    boolean ready;

    Connection(Terrain terrain, SerialWork work) {
      this.terrain = terrain;
      this.work = work;
    }
  }
}
