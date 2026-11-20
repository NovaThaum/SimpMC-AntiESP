package cn.simpmc.antiesp;

import cn.simpmc.antiesp.core.*;
import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import java.util.*;
import java.util.concurrent.*;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

public final class AntiEspPlugin extends JavaPlugin implements Listener, TabCompleter {
  final Map<UUID, ViewerState> viewers = new ConcurrentHashMap<>();
  final EntityIndex entities = new EntityIndex();
  private CitizensSupport citizens;
  private DecentHologramsSupport decentHolograms;
  private SkinProtection skins;
  volatile Settings settings;
  private PacketFilter filter;
  private BukkitTask task;
  private ExecutorService workers;
  private final Map<UUID, Map<Long, CapturedChunk>> snapshotCache = new HashMap<>();
  private final Map<UUID, Set<Long>> dirty = new ConcurrentHashMap<>();

  private record CapturedChunk(ChunkSnapshot snapshot, int ceiling) {}

  private final Set<Integer> hologramRequests = ConcurrentHashMap.newKeySet();
  private final Map<Integer, Boolean> hologramIds = new ConcurrentHashMap<>();

  volatile long tick;
  long lastTickMicros;
  private final DurationSamples tickTimes = new DurationSamples(200);
  private final DurationSamples entityTimes = new DurationSamples(200);
  private final DurationSamples blockTimes = new DurationSamples(200);
  private final DurationSamples recoveryTimes = new DurationSamples(200);

  @Override
  public void onEnable() {
    if (!Bukkit.getMinecraftVersion().equals("1.21.11")) {
      getLogger().severe("This build requires Paper 1.21.11.");
      getServer().getPluginManager().disablePlugin(this);
      return;
    }
    saveDefaultConfig();
    migrateConfig();
    settings = Settings.read(getConfig());
    ChunkPrivacy.initializeOpacity();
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
    skins = new SkinProtection(this);
    entities.initialize();
    citizens = CitizensSupport.load(this);
    if (citizens != null) citizens.refresh();
    decentHolograms = DecentHologramsSupport.load(this);
    Bukkit.getPluginManager().registerEvents(this, this);
    filter = new PacketFilter(this);
    PacketEvents.getAPI().getEventManager().registerListener(filter);
    for (Player p : Bukkit.getOnlinePlayers()) add(p);
    Objects.requireNonNull(getCommand("antiesp")).setTabCompleter(this);
    tick();
    task = Bukkit.getScheduler().runTaskTimer(this, this::tick, 1, 1);
    getLogger()
        .info(
            "SimpMC-AntiESP all-entity LOS and initial chunk privacy active. PacketEvents "
                + PacketEvents.getAPI().getVersion());
  }

  private void migrateConfig() {
    if (getConfig().getInt("config-version", 1) < 2) {
      for (String path :
          List.of(
              "blocks.mask-enclosed",
              "blocks.masked-checks-per-tick",
              "blocks.max-chunks-per-player")) getConfig().set(path, null);
      getConfig().set("config-version", 2);
      saveConfig();
    }
    if (getConfig().getInt("config-version", 1) < 3) {
      getConfig().set("players.max-distance", null);
      getConfig().set("blocks.max-distance", null);
      getConfig().set("config-version", 3);
      saveConfig();
    }
    if (getConfig().getInt("config-version", 1) < 4) {
      getConfig().set("players.bounds-expansion", null);
      getConfig().set("config-version", 4);
      saveConfig();
    }
    if (getConfig().getInt("config-version", 1) < 5) {
      getConfig().set("config-version", 5);
      saveConfig();
    }
    if (!getConfig().isSet("blocks.max-work-micros-per-player")) {
      getConfig().set("blocks.max-work-micros-per-player", 1500);
      saveConfig();
    }
    if (getConfig().getInt("config-version", 1) < 6) {
      if (!getConfig().isSet("skins.fill-transparent"))
        getConfig().set("skins.fill-transparent", true);
      if (!getConfig().isSet("skins.mineskin-api-key"))
        getConfig().set("skins.mineskin-api-key", "");
      getConfig().set("config-version", 6);
      saveConfig();
    }
    if (getConfig().getInt("config-version", 1) < 7) {
      getConfig().set("entities.enabled", getConfig().getBoolean("players.enabled", true));
      getConfig().set("players.enabled", null);
      getConfig().set("players.check-interval-ticks", null);
      getConfig().set("players.hide-delay-ticks", null);
      getConfig().set("config-version", 7);
      saveConfig();
    }
  }

  ViewerState connection(User user) {
    return viewers.compute(
        user.getUUID(),
        (id, old) -> {
          if (old != null && (old.connection == null || old.connection == user)) {
            old.connection = user;
            return old;
          }
          if (old != null) {
            old.closed = true;
            if (old.work != null) old.work.close();
          }
          ViewerState fresh = new ViewerState(null, settings.pendingLimit());
          fresh.work = new SerialWork(workers);
          fresh.connection = user;
          return fresh;
        });
  }

  private ViewerState add(Player p) {
    User user = PacketEvents.getAPI().getPlayerManager().getUser(p);
    ViewerState state =
        user != null
            ? connection(user)
            : viewers.computeIfAbsent(
                p.getUniqueId(),
                id -> {
                  ViewerState fresh = new ViewerState(null, settings.pendingLimit());
                  fresh.work = new SerialWork(workers);
                  return fresh;
                });
    entities.update(p);
    publish(p, p.getEyeLocation());
    return state;
  }

  private void submit(ViewerState s, Runnable task) {
    if (s.closed) return;
    if (!s.work.submit(
        () -> {
          if (!s.closed && !s.overloaded)
            try {
              task.run();
            } catch (Throwable error) {
              s.overloaded = true;
              getLogger().log(java.util.logging.Level.SEVERE, "Async visibility failure", error);
            }
        })) s.overloaded = true;
  }

  void changed(UUID world, long chunk) {
    if (world != null) dirty.computeIfAbsent(world, k -> ConcurrentHashMap.newKeySet()).add(chunk);
  }

  private void invalidateSnapshots() {
    for (var entry : dirty.entrySet())
      for (long key : entry.getValue().toArray(Long[]::new))
        if (entry.getValue().remove(key)) {
          var cached = snapshotCache.get(entry.getKey());
          if (cached != null) cached.remove(key);
        }
  }

  private void publish(Player player, Location eye) {
    ViewerState s = viewers.get(player.getUniqueId());
    if (s == null) return;
    World world = eye.getWorld();
    s.claimed = Set.copyOf(s.paperHidden);
    int range =
        ViewRange.effective(
                player.getViewDistance(),
                player.getSendViewDistance(),
                player.getClientViewDistance())
            .chunks();
    Map<Long, ChunkSnapshot> chunks = new HashMap<>();
    Map<Long, CapturedChunk> saved =
        snapshotCache.computeIfAbsent(world.getUID(), k -> new HashMap<>());
    int cx = eye.getBlockX() >> 4, cz = eye.getBlockZ() >> 4, ceiling = world.getMinHeight();
    for (int dx = -range - 1; dx <= range + 1; dx++)
      for (int dz = -range - 1; dz <= range + 1; dz++) {
        int x = cx + dx, z = cz + dz;
        if (!world.isChunkLoaded(x, z)) continue;
        long key = BlockPos.chunkKey(x, z);
        CapturedChunk capture =
            saved.computeIfAbsent(
                key,
                k -> {
                  ChunkSnapshot snapshot =
                      world.getChunkAt(x, z).getChunkSnapshot(true, false, false);
                  int highest = world.getMinHeight();
                  for (int xx = 0; xx < 16; xx++)
                    for (int zz = 0; zz < 16; zz++)
                      highest = Math.max(highest, snapshot.getHighestBlockYAt(xx, zz) + 1);
                  return new CapturedChunk(snapshot, highest);
                });
        chunks.put(key, capture.snapshot());
        ceiling = Math.max(ceiling, capture.ceiling());
      }
    Map<Integer, Observation.Target> targets = new HashMap<>();
    for (EntityIndex.Info info : entities.byId.values()) {
      if (!info.world().equals(world.getUID()) || info.uuid().equals(player.getUniqueId()))
        continue;
      Entity target = entities.entity(info.uuid());
      if (target == null) continue;
      var box = target.getBoundingBox();
      targets.put(
          info.id(),
          new Observation.Target(
              info.id(),
              info.uuid(),
              box.getMinX(),
              box.getMinY(),
              box.getMinZ(),
              box.getMaxX(),
              box.getMaxY(),
              box.getMaxZ(),
              info.forcedHidden()));
    }
    s.observation =
        new Observation(
            world.getUID(),
            player.getUniqueId(),
            eye.getX(),
            eye.getY(),
            eye.getZ(),
            range,
            world.getMinHeight(),
            world.getMaxHeight(),
            ceiling,
            bypass(player),
            tick,
            Map.copyOf(chunks),
            Map.copyOf(targets));
  }

  void prepare(ViewerState s, Observation f) {
    if (f == null) return;
    if (s.world != null && !s.world.equals(f.world())) {
      s.resetDimension();
      s.hidden.clear();
      s.suppressedSpawns.clear();
    }
    s.world = f.world();
    s.ready = true;
    s.awaitingWorld = false;
    s.bypass = f.bypass();
    s.viewChunks = f.range();
    s.terrain.source = f;
    s.terrain.camera(f.x(), f.y(), f.z(), f.range());
  }

  boolean visible(ViewerState s, int id) {
    Observation f = s.observation;
    if (f == null || s.world != null && !s.world.equals(f.world())) return false;
    if (id == s.connection.getEntityId()) return true;
    Observation.Target target = f.targets().get(id);
    if (target == null || target.forcedHidden() || s.packetInvisible.contains(id)) return false;
    if (f.bypass() || !settings.entities()) return true;
    prepare(s, f);
    return new Visibility(f, s.terrain).entity(target);
  }

  private boolean bypass(Player p) {
    return p.hasPermission("simpmc.antiesp.bypass")
        || settings.excludedWorlds().contains(p.getWorld().getName());
  }

  boolean decentHologram(int entityId) {
    if (decentHolograms == null) return false;
    Boolean known = hologramIds.get(entityId);
    if (known == null && hologramRequests.size() < 4096) hologramRequests.add(entityId);
    return Boolean.TRUE.equals(known);
  }

  SkinProtection skins() {
    return skins;
  }

  @EventHandler(priority = EventPriority.LOWEST)
  public void join(PlayerJoinEvent e) {
    add(e.getPlayer());
  }

  @EventHandler
  public void quit(PlayerQuitEvent e) {
    UUID id = e.getPlayer().getUniqueId();
    ViewerState s = viewers.remove(id);
    if (s != null) {
      s.closed = true;
      s.work.close();
    }
    entities.remove(e.getPlayer());
    for (ViewerState other : viewers.values())
      submit(
          other,
          () -> {
            other.hidden.remove(id);
            other.lastSeen.remove(id);
            other.suppressedSpawns.remove(id);
          });
  }

  @EventHandler
  public void entityAdd(EntityAddToWorldEvent e) {
    entities.update(e.getEntity());
  }

  @EventHandler
  public void entityRemove(EntityRemoveFromWorldEvent e) {
    Entity entity = e.getEntity();
    entities.remove(entity);
    int id = entity.getEntityId();
    UUID uuid = entity.getUniqueId();
    for (ViewerState s : viewers.values())
      submit(
          s,
          () -> {
            s.knownEntities.remove(id);
            s.packetInvisible.remove(id);
            s.presentationEntities.remove(id);
            s.suppressedSpawns.remove(uuid);
            s.lastSeen.remove(uuid);
          });
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void track(PlayerTrackEntityEvent e) {
    if (e.getEntity() == e.getPlayer()) return;
    entities.update(e.getEntity());
    if (!viewers.containsKey(e.getPlayer().getUniqueId())) add(e.getPlayer());
    // Tracking establishes lifecycle only. The worker decides whether each encoded
    // spawn/update may reach the client; no ray tracing runs in this callback.
    ViewerState state = viewers.get(e.getPlayer().getUniqueId());
    if (state.observation == null
        || !state.observation.targets().containsKey(e.getEntity().getEntityId()))
      publish(e.getPlayer(), e.getPlayer().getEyeLocation());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void gameMode(PlayerGameModeChangeEvent e) {
    if (e.getNewGameMode() == GameMode.SPECTATOR)
      forceHidden(e.getPlayer(), e.getPlayer().isInvisible(), true);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void potion(EntityPotionEffectEvent e) {
    if (e.getModifiedType() == PotionEffectType.INVISIBILITY
        && e.getNewEffect() != null
        && (e.getOldEffect() == null || e.isOverride())) {
      forceHidden(
          e.getEntity(),
          true,
          e.getEntity() instanceof Player p && p.getGameMode() == GameMode.SPECTATOR);
    }
  }

  private void forceHidden(Entity target, boolean invisible, boolean spectator) {
    entities.publish(target, invisible, spectator);
    EntityIndex.Info info = entities.byUuid.get(target.getUniqueId());
    if (info == null || !info.forcedHidden()) return;
    for (Player viewer : Bukkit.getOnlinePlayers()) {
      ViewerState s = viewers.get(viewer.getUniqueId());
      if (s == null || viewer == target) continue;
      publish(viewer, viewer.getEyeLocation());
      submit(
          s,
          () -> {
            s.packetInvisible.add(info.id());
            if (s.hidden.add(info.uuid())) {
              s.connection.sendPacketSilently(new WrapperPlayServerDestroyEntities(info.id()));
              s.claims.add(new ViewerState.Claim(info.world(), info.uuid(), true));
            }
          });
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void teleport(PlayerTeleportEvent e) {
    if (e.getTo() != null && viewers.containsKey(e.getPlayer().getUniqueId()))
      publish(e.getPlayer(), e.getTo().clone().add(0, e.getPlayer().getEyeHeight(), 0));
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void respawn(PlayerRespawnEvent e) {
    if (viewers.containsKey(e.getPlayer().getUniqueId()))
      publish(
          e.getPlayer(), e.getRespawnLocation().clone().add(0, e.getPlayer().getEyeHeight(), 0));
  }

  @EventHandler
  public void world(PlayerChangedWorldEvent e) {
    publish(e.getPlayer(), e.getPlayer().getEyeLocation());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void place(BlockPlaceEvent e) {
    markKnownChange(e.getPlayer(), e.getBlockPlaced().getLocation());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void multiPlace(BlockMultiPlaceEvent e) {
    for (var state : e.getReplacedBlockStates())
      markKnownChange(e.getPlayer(), state.getLocation());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void breakBlock(BlockBreakEvent e) {
    markKnownChange(e.getPlayer(), e.getBlock().getLocation());
  }

  private void markKnownChange(Player p, Location location) {
    changed(
        location.getWorld().getUID(),
        BlockPos.chunkKey(location.getBlockX() >> 4, location.getBlockZ() >> 4));
  }

  private void tick() {
    long start = System.nanoTime();
    tick++;
    invalidateSnapshots();
    entities.refresh();
    if (citizens != null) citizens.refresh();
    if (decentHolograms != null)
      for (int id : hologramRequests.toArray(Integer[]::new)) {
        if (hologramRequests.remove(id)) {
          if (hologramIds.size() >= 4096) hologramIds.clear();
          hologramIds.put(id, decentHolograms.contains(id));
        }
      }
    List<Player> online = List.copyOf(Bukkit.getOnlinePlayers());
    if (skins != null && tick % 20 == 0) skins.pulse(online);
    for (Player p : online) {
      ViewerState s = viewers.get(p.getUniqueId());
      if (s == null) s = add(p);
      if (s.overloaded) {
        getLogger()
            .warning("Closing protected connection " + p.getUniqueId() + ": " + s.overloadReason);
        p.kick(Component.text(settings.overloadMessage()));
        continue;
      }
      publish(p, p.getEyeLocation());
      ViewerState.Claim claim;
      while ((claim = s.claims.poll()) != null) {
        if (!p.getWorld().getUID().equals(claim.world())) continue;
        Entity target = entities.entity(claim.target());
        if (target == null) continue;
        if (claim.hide()) {
          if (s.paperHidden.add(claim.target())) p.hideEntity(this, target);
        } else if (s.paperHidden.remove(claim.target())) {
          long recoveryStart = System.nanoTime();
          p.showEntity(this, target);
          if (citizens != null) citizens.restore(p, target, s);
          recoveryTimes.add(System.nanoTime() - recoveryStart);
        }
      }
      ViewerState state = s;
      if (s.connection != null && s.scheduled.compareAndSet(false, true)) {
        if (!s.work.submitMaintenance(
            () -> {
              try {
                if (!state.closed && !state.overloaded) {
                  Observation f = state.observation;
                  // Network respawn/chunk jobs own world transitions. Maintenance must
                  // not replace old-world terrain while those ordered jobs are pending.
                  if (f == null || state.world != null && !state.world.equals(f.world())) return;
                  prepare(state, f);
                  long entityStart = System.nanoTime();
                  updateEntities(state, f);
                  entityTimes.add(System.nanoTime() - entityStart);
                  long blockStart = System.nanoTime();
                  updateBlocks(state, f);
                  blockTimes.add(System.nanoTime() - blockStart);
                  state.publishReport();
                }
              } catch (Throwable error) {
                state.overloaded = true;
                getLogger().log(java.util.logging.Level.SEVERE, "Async visibility failure", error);
              } finally {
                state.scheduled.set(false);
              }
            })) {
          s.scheduled.set(false);
          s.overloaded = true;
        }
      }
    }
    Map<UUID, Set<Long>> keep = new HashMap<>();
    for (ViewerState s : viewers.values()) {
      Observation f = s.observation;
      if (f != null)
        keep.computeIfAbsent(f.world(), k -> new HashSet<>()).addAll(f.chunks().keySet());
    }
    snapshotCache.keySet().retainAll(keep.keySet());
    dirty.keySet().retainAll(keep.keySet());
    snapshotCache.forEach((world, map) -> map.keySet().retainAll(keep.get(world)));
    lastTickMicros = (System.nanoTime() - start) / 1000;
    tickTimes.add(System.nanoTime() - start);
  }

  private void updateEntities(ViewerState s, Observation f) {
    Set<UUID> allowed = new HashSet<>();
    for (var target : f.targets().values()) {
      // Classify real snapshot targets before their first native tracking packets.
      // This also lets Paper stop hidden-entity updates while initial chunks queue.
      EntityIndex.Info info = entities.byId.get(target.id());
      if (info != null && !info.privacyInvisible()) s.packetInvisible.remove(target.id());
      boolean visible = visible(s, target.id());
      if (visible) allowed.add(target.uuid());
      if (!visible) {
        if (s.hidden.add(target.uuid())) {
          s.connection.sendPacketSilently(new WrapperPlayServerDestroyEntities(target.id()));
          s.claims.add(new ViewerState.Claim(f.world(), target.uuid(), true));
        }
      } else if (s.hidden.remove(target.uuid())
          || s.suppressedSpawns.contains(target.uuid())
          || s.claimed.contains(target.uuid())) {
        // Paper must own a hide claim before showEntity can trigger pairing again.
        if (s.suppressedSpawns.remove(target.uuid()))
          s.claims.add(new ViewerState.Claim(f.world(), target.uuid(), true));
        s.claims.add(new ViewerState.Claim(f.world(), target.uuid(), false));
      }
    }
    s.allowed = Set.copyOf(allowed);
    for (var entry : s.virtual.entrySet()) {
      VirtualPresentation virtual = entry.getValue();
      if (!virtual.approved) virtual.approved = decentHologram(entry.getKey());
      boolean visible =
          virtual.approved
              && (s.bypass || !settings.entities() || s.terrain.visible(virtual.position()));
      if (visible && !virtual.sent) virtual.show(s.connection);
      else if (!visible && virtual.sent) virtual.hide(s.connection);
    }
  }

  private void updateBlocks(ViewerState s, Observation f) {
    User user = s.connection;
    boolean bypass = s.bypass || !settings.blocks();
    if (bypass) s.terrain.release(user, s.terrain::contains);
    s.updateEye(f.x(), f.y(), f.z());
    long started = System.nanoTime(), budget = settings.blockBudgetMicros() * 1000L;
    int effects = Math.min(settings.checks(), s.effects.size());
    while (effects-- > 0 && System.nanoTime() - started < budget / 3) {
      var effect = s.effects.removeFirst();
      if (System.nanoTime() - effect.created() > 250_000_000L) continue;
      if (bypass || s.terrain.visible(effect.pos())) user.sendPacketSilently(effect.packet());
    }
    int count = Math.min(settings.checks(), s.pendingChecksRemaining);
    while (count-- > 0 && System.nanoTime() - started < budget) {
      var e = s.pending.poll();
      if (e == null) break;
      s.pendingChecksRemaining--;
      if (!s.terrain.contains(e.getKey().chunkKey())) continue;
      if (bypass || s.terrain.visible(e.getKey())) {
        if (e.getValue().block() != null) user.sendPacketSilently(e.getValue().block());
        if (e.getValue().tile() != null) user.sendPacketSilently(e.getValue().tile());
        s.terrain.delivered(e.getKey());
        s.restoredBlocks++;
      } else s.requeue(e.getKey(), e.getValue());
    }
    s.terrain.recover(
        s, new Visibility(f, s.terrain), settings.terrainChecks(), started + budget, user, bypass);
    if (System.nanoTime() - started >= budget
        && (s.pendingChecksRemaining > 0 || !s.effects.isEmpty() || s.terrain.pending()))
      s.blockBudgetHits++;
  }

  @Override
  public void onDisable() {
    if (task != null) task.cancel();
    if (skins != null) skins.close();
    if (filter != null) PacketEvents.getAPI().getEventManager().unregisterListener(filter);
    for (ViewerState s : viewers.values()) {
      s.closed = true;
      if (s.work != null) s.work.close();
    }
    if (workers != null) workers.shutdown();
    if (filter != null)
      for (Player p : Bukkit.getOnlinePlayers()) p.kick(Component.text("AntiESP 已停止，请重新连接以同步世界。"));
    viewers.clear();
    snapshotCache.clear();
  }

  @Override
  public boolean onCommand(CommandSender sender, Command c, String label, String[] args) {
    if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
      reloadConfig();
      migrateConfig();
      Settings next = Settings.read(getConfig());
      if (next.pendingLimit() != settings.pendingLimit())
        sender.sendMessage("队列容量修改对新连接生效；其他配置立即生效。");
      settings = next;
      if (skins != null) skins.configure();
      sender.sendMessage("配置已重载。全实体视线和区块保护已更新；首次区块保护请重新连接验证。");
      return true;
    }
    long queuedBytes = 0;
    for (ViewerState s : viewers.values()) queuedBytes += s.pendingBytes.get();
    sender.sendMessage("异步可见性工作线程已启用 | 排队原始包: " + queuedBytes + " bytes");
    long terrain = 0,
        hidden = 0,
        pending = 0,
        blocked = 0,
        restored = 0,
        immediate = 0,
        effects = 0,
        budgetHits = 0;
    for (ViewerState s : viewers.values()) {
      var report = s.report;
      hidden += report.hidden();
      terrain += report.terrain();
      pending += report.pending();
      blocked += report.blocked();
      restored += report.restored();
      immediate += report.immediate();
      effects += report.effects();
      budgetHits += report.budgetHits();
    }
    sender.sendMessage(
        "SimpMC-AntiESP " + getPluginMeta().getVersion() + " | Paper 1.21.11 | 全实体视线 + 初始区块保护");
    if (sender instanceof Player p) {
      var range =
          ViewRange.effective(
              p.getViewDistance(), p.getSendViewDistance(), p.getClientViewDistance());
      sender.sendMessage(
          "视距: 服务器/每玩家 "
              + p.getViewDistance()
              + " | 发送 "
              + p.getSendViewDistance()
              + " | 客户端 "
              + p.getClientViewDistance()
              + " | 有效 "
              + range.chunks()
              + " 区块 (水平 "
              + range.chunks() * 16
              + " 格；仍受实体跟踪范围限制)");
    }
    sender.sendMessage(
        "隐藏实体关系: "
            + hidden
            + " | 区块快照: "
            + terrain
            + " | 待同步坐标: "
            + pending
            + " | 累计拦截: "
            + blocked
            + " | 恢复: "
            + restored
            + " | 可见更新即时放行: "
            + immediate
            + " | 可见效果即时放行: "
            + effects
            + " | 方块预算触顶: "
            + budgetHits
            + " | 上次检查: "
            + lastTickMicros
            + " μs");
    sender.sendMessage(
        "最近最多 200 tick 耗时（平均 / P95 / 最大，μs）：总计 "
            + timing(tickTimes)
            + " | 异步实体计算 "
            + timing(entityTimes)
            + " | 异步方块/效果计算 "
            + timing(blockTimes));
    sender.sendMessage(
        "恢复调用耗时（确认允许至 showEntity/适配调用结束，μs）："
            + timing(recoveryTimes)
            + " | 累计调用 "
            + recoveryTimes.snapshot().totalCount()
            + "；不含露出前检测等待、网络及客户端显示时间。");
    if (skins != null) sender.sendMessage(skins.status());
    return true;
  }

  private static String timing(DurationSamples samples) {
    var s = samples.snapshot();
    if (s.samples() == 0) return "暂无样本";
    return String.format(
        Locale.ROOT,
        "%.1f / %.1f / %.1f (%d 样本)",
        s.averageMicros(),
        s.p95Micros(),
        s.maxMicros(),
        s.samples());
  }

  @Override
  public List<String> onTabComplete(CommandSender s, Command c, String label, String[] args) {
    return args.length == 1 ? List.of("status", "reload") : List.of();
  }
}
