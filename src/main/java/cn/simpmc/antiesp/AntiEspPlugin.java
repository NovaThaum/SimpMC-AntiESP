package cn.simpmc.antiesp;

import cn.simpmc.antiesp.core.*;
import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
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
          ViewerState fresh = new ViewerState(null, settings.pendingLimit());
          fresh.connection = user;
          return fresh;
        });
  }

  private ViewerState add(Player p) {
    User user = PacketEvents.getAPI().getPlayerManager().getUser(p);
    ViewerState s =
        user != null
            ? connection(user)
            : viewers.computeIfAbsent(
                p.getUniqueId(), id -> new ViewerState(null, settings.pendingLimit()));
    synchronized (s) {
      s.world = p.getWorld().getUID();
      s.ready = true;
      s.bypass = bypass(p);
      Location eye = p.getEyeLocation();
      s.terrain.camera(
          eye.getX(),
          eye.getY(),
          eye.getZ(),
          ViewRange.effective(
                  p.getViewDistance(), p.getSendViewDistance(), p.getClientViewDistance())
              .chunks());
    }
    entities.update(p);
    return s;
  }

  private boolean bypass(Player p) {
    return p.hasPermission("simpmc.antiesp.bypass")
        || settings.excludedWorlds().contains(p.getWorld().getName());
  }

  boolean decentHologram(int entityId) {
    return decentHolograms != null && decentHolograms.contains(entityId);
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
    viewers.remove(id);
    entities.remove(e.getPlayer());
    for (ViewerState s : viewers.values())
      synchronized (s) {
        s.hidden.remove(id);
        s.lastSeen.remove(id);
        s.suppressedSpawns.remove(id);
      }
  }

  @EventHandler
  public void entityAdd(EntityAddToWorldEvent e) {
    entities.update(e.getEntity());
  }

  @EventHandler
  public void entityRemove(EntityRemoveFromWorldEvent e) {
    Entity entity = e.getEntity();
    entities.remove(entity);
    for (ViewerState s : viewers.values())
      synchronized (s) {
        s.knownEntities.remove(entity.getEntityId());
        s.packetInvisible.remove(entity.getEntityId());
        s.presentationEntities.remove(entity.getEntityId());
        s.suppressedSpawns.remove(entity.getUniqueId());
        s.lastSeen.remove(entity.getUniqueId());
      }
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void track(PlayerTrackEntityEvent e) {
    Entity target = e.getEntity();
    Player viewer = e.getPlayer();
    if (target == viewer) return;
    entities.update(target);
    ViewerState s = viewers.get(viewer.getUniqueId());
    if (s == null) s = add(viewer);
    synchronized (s) {
      s.knownEntities.put(target.getEntityId(), target.getUniqueId());
      EntityIndex.Info info = entities.byUuid.get(target.getUniqueId());
      // First tracking may occur after this tick's scan. Check current geometry here instead
      // of denying a visible new target only because its UUID has no prior allow entry.
      if (!info.forcedHidden()
          && settings.entities()
          && !s.bypass
          && !s.allowed.contains(target.getUniqueId())
          && new Visibility(viewer).entity(target)) {
        Set<UUID> allowed = new HashSet<>(s.allowed);
        allowed.add(target.getUniqueId());
        s.allowed = Set.copyOf(allowed);
      }
      if (info.forcedHidden()
          || settings.entities() && !s.bypass && !s.allowed.contains(target.getUniqueId())) {
        e.setCancelled(true);
        s.suppressedSpawns.add(target.getUniqueId());
      }
    }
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
    if (!entities.byUuid.get(target.getUniqueId()).forcedHidden()) return;
    for (Player viewer : Bukkit.getOnlinePlayers()) {
      if (viewer == target) continue;
      ViewerState s = viewers.get(viewer.getUniqueId());
      if (s == null) continue;
      synchronized (s) {
        if (s.hidden.add(target.getUniqueId())) hide(viewer, target, s);
      }
    }
  }

  private void hide(Player viewer, Entity target, ViewerState state) {
    // Citizens packet NPCs are not in Paper's tracker. Explicitly remove a previously sent
    // entity as well as registering our Paper visibility claim.
    if (state.knownEntities.containsKey(target.getEntityId()) && state.connection != null)
      state.connection.sendPacketSilently(
          new WrapperPlayServerDestroyEntities(target.getEntityId()));
    viewer.hideEntity(this, target);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void teleport(PlayerTeleportEvent e) {
    ViewerState s = viewers.get(e.getPlayer().getUniqueId());
    if (s == null) return;
    synchronized (s) {
      s.allowed = Set.of();
      if (e.getTo() != null)
        s.terrain.camera(
            e.getTo().getX(),
            e.getTo().getY() + e.getPlayer().getEyeHeight(),
            e.getTo().getZ(),
            s.viewChunks);
      if (e.getTo() != null && e.getFrom().getWorld() != e.getTo().getWorld()) {
        s.resetDimension();
        s.world = e.getTo().getWorld().getUID();
      }
    }
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void respawn(PlayerRespawnEvent e) {
    ViewerState s = viewers.get(e.getPlayer().getUniqueId());
    if (s != null)
      synchronized (s) {
        s.resetDimension();
        s.world = e.getRespawnLocation().getWorld().getUID();
      }
  }

  @EventHandler
  public void world(PlayerChangedWorldEvent e) {
    ViewerState s = viewers.get(e.getPlayer().getUniqueId());
    if (s != null)
      synchronized (s) {
        s.world = e.getPlayer().getWorld().getUID();
        s.awaitingWorld = false;
      }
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

  private void markKnownChange(Player player, Location location) {
    ViewerState s = viewers.get(player.getUniqueId());
    if (s == null) return;
    synchronized (s) {
      if (location.getWorld().getUID().equals(s.world))
        s.markKnownChange(
            new BlockPos(location.getBlockX(), location.getBlockY(), location.getBlockZ()),
            System.nanoTime());
    }
  }

  private void tick() {
    long start = System.nanoTime();
    tick++;
    entities.refresh();
    if (citizens != null) citizens.refresh();
    List<Player> online = List.copyOf(Bukkit.getOnlinePlayers());
    if (skins != null && tick % 20 == 0) skins.pulse(online);
    List<Entity> forced = entities.forcedHidden();
    List<ViewerFrame> frames = new ArrayList<>(online.size());
    for (Player p : online) {
      ViewerState s = viewers.get(p.getUniqueId());
      if (s == null) s = add(p);
      synchronized (s) {
        s.expireKnownChanges(System.nanoTime());
        if (s.overloaded) {
          p.kick(Component.text(settings.overloadMessage()));
          continue;
        }
        if (s.awaitingWorld && s.world != null && !s.world.equals(p.getWorld().getUID())) continue;
        if (!p.getWorld().getUID().equals(s.world)) {
          s.resetBlocks();
          s.world = p.getWorld().getUID();
          s.allowed = Set.of();
        }
        s.awaitingWorld = false;
        s.bypass = bypass(p);
        Visibility visibility = new Visibility(p);
        s.viewChunks = visibility.viewChunks();
        s.terrain.camera(visibility.eyeX(), visibility.eyeY(), visibility.eyeZ(), s.viewChunks);
        updateEntities(p, s, forced, visibility);
        frames.add(new ViewerFrame(p, s, visibility));
      }
    }
    long entitiesDone = System.nanoTime();
    // Every observer's entity recovery runs before anyone's block/effect backlog.
    for (ViewerFrame frame : frames) {
      Player p = frame.player();
      ViewerState s = frame.state();
      synchronized (s) {
        if (!p.isOnline()
            || viewers.get(p.getUniqueId()) != s
            || s.overloaded
            || s.awaitingWorld
            || !p.getWorld().getUID().equals(s.world)) continue;
        // A tracking callback may have changed the world since the entity phase.
        frame.visibility().refresh(p);
        updateBlocks(p, s, frame.visibility());
      }
    }
    long end = System.nanoTime();
    entityTimes.add(entitiesDone - start);
    blockTimes.add(end - entitiesDone);
    tickTimes.add(end - start);
    lastTickMicros = (end - start) / 1000;
  }

  private record ViewerFrame(Player player, ViewerState state, Visibility visibility) {}

  private void updateEntities(
      Player viewer, ViewerState s, List<Entity> forced, Visibility visibility) {
    Map<UUID, Entity> targets = new LinkedHashMap<>();
    for (UUID id : s.knownEntities.values()) {
      Entity target = entities.entity(id);
      if (target != null) targets.put(id, target);
    }
    for (Entity target : forced)
      if (target.getWorld() == viewer.getWorld()) targets.put(target.getUniqueId(), target);
    for (UUID id : s.hidden) {
      Entity target = entities.entity(id);
      if (target != null) targets.put(id, target);
    }
    for (UUID id : s.suppressedSpawns) {
      Entity target = entities.entity(id);
      if (target != null) targets.put(id, target);
    }
    Set<UUID> allowed = new HashSet<>();
    Map<UUID, Long> recoveryReady = null;
    for (Entity target : targets.values()) {
      UUID id = target.getUniqueId();
      if (target == viewer) continue;
      EntityIndex.Info info = entities.byUuid.get(id);
      if (info == null) continue;
      if (!info.privacyInvisible()) s.packetInvisible.remove(info.id());
      boolean occlusion = settings.entities();
      boolean los = true;
      if (EntityPolicy.needsLineOfSight(
          info.privacyInvisible(), info.spectator(), s.bypass, occlusion)) {
        los = visibility.entity(target);
      }
      boolean visible =
          EntityPolicy.visible(
              false, info.privacyInvisible(), info.spectator(), s.bypass, occlusion, los);
      if (visible) s.lastSeen.put(id, tick);
      if (visible) {
        allowed.add(id);
        if (s.hidden.contains(id) || s.suppressedSpawns.contains(id)) {
          if (recoveryReady == null) recoveryReady = new HashMap<>();
          recoveryReady.put(id, System.nanoTime());
        }
      }
    }
    s.allowed = Set.copyOf(allowed);
    for (VirtualPresentation virtual : s.virtual.values()) {
      boolean visible = s.bypass || !settings.entities() || visibility.block(virtual.position());
      if (visible && !virtual.sent) virtual.show(s.connection);
      else if (!visible && virtual.sent) virtual.hide(s.connection);
    }
    for (Entity target : targets.values()) {
      UUID id = target.getUniqueId();
      if (target == viewer) continue;
      if (s.suppressedSpawns.remove(id) && !s.hidden.contains(id)) {
        s.hidden.add(id);
        hide(viewer, target, s);
      }
      if (!allowed.contains(id) && s.hidden.add(id)) hide(viewer, target, s);
      else if (allowed.contains(id) && s.hidden.remove(id)) {
        viewer.showEntity(this, target);
        if (citizens != null) citizens.restore(viewer, target, s);
        if (recoveryReady != null && recoveryReady.containsKey(id))
          recoveryTimes.add(System.nanoTime() - recoveryReady.get(id));
      }
    }
    s.hidden.removeIf(id -> entities.entity(id) == null);
    s.lastSeen.keySet().retainAll(targets.keySet());
  }

  private void updateBlocks(Player p, ViewerState s, Visibility visibility) {
    boolean bypass = s.bypass || !settings.blocks();
    User user = PacketEvents.getAPI().getPlayerManager().getUser(p);
    if (user == null) return;
    if (bypass) s.terrain.release(user, p::isChunkSent);
    s.updateEye(visibility.eyeX(), visibility.eyeY(), visibility.eyeZ());
    long started = System.nanoTime();
    long budget = settings.blockBudgetMicros() * 1000L;
    long effectBudget = s.pendingChecksRemaining == 0 ? budget : budget / 3;
    int effects = Math.min(settings.checks(), s.effects.size());
    while (effects-- > 0 && System.nanoTime() - started < effectBudget) {
      var effect = s.effects.removeFirst();
      BlockPos pos = effect.pos();
      if (System.nanoTime() - effect.created() > 250_000_000L) continue;
      if (bypass || visibility.block(pos)) user.sendPacketSilently(effect.packet());
    }
    int count = Math.min(settings.checks(), s.pendingChecksRemaining);
    while (count-- > 0 && System.nanoTime() - started < budget) {
      var e = s.pending.poll();
      if (e == null) break;
      s.pendingChecksRemaining--;
      BlockPos pos = e.getKey();
      if (!p.isChunkSent(pos.chunkKey()) || !p.getWorld().isChunkLoaded(pos.x() >> 4, pos.z() >> 4))
        continue;
      if (bypass || visibility.block(pos)) {
        if (e.getValue().block() != null) user.sendPacketSilently(e.getValue().block());
        if (e.getValue().tile() != null) user.sendPacketSilently(e.getValue().tile());
        s.terrain.delivered(pos);
        s.restoredBlocks++;
      } else s.requeue(pos, e.getValue());
    }
    s.terrain.recover(s, visibility, settings.terrainChecks(), started + budget, user, bypass);
    if (System.nanoTime() - started >= budget
        && (s.pendingChecksRemaining > 0 || !s.effects.isEmpty() || s.terrain.pending()))
      s.blockBudgetHits++;
  }

  @Override
  public void onDisable() {
    if (task != null) task.cancel();
    if (skins != null) skins.close();
    if (filter != null) PacketEvents.getAPI().getEventManager().unregisterListener(filter);
    for (Player p : Bukkit.getOnlinePlayers()) {
      ViewerState s = viewers.get(p.getUniqueId());
      if (s == null) continue;
      synchronized (s) {
        for (UUID id : s.hidden) {
          Entity target = entities.entity(id);
          if (target != null) {
            p.showEntity(this, target);
            if (citizens != null) citizens.restore(p, target, s);
          }
        }
        User user = PacketEvents.getAPI().getPlayerManager().getUser(p);
        if (user != null && p.getWorld().getUID().equals(s.world)) {
          s.terrain.release(user, p::isChunkSent);
          for (VirtualPresentation virtual : s.virtual.values())
            if (!virtual.sent) virtual.show(user);
          var e = s.pending.poll();
          while (e != null) {
            if (p.isChunkSent(e.getKey().chunkKey())) {
              if (e.getValue().block() != null) user.sendPacketSilently(e.getValue().block());
              if (e.getValue().tile() != null) user.sendPacketSilently(e.getValue().tile());
            }
            e = s.pending.poll();
          }
        }
      }
    }
    viewers.clear();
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
    long terrain = 0,
        hidden = 0,
        pending = 0,
        blocked = 0,
        restored = 0,
        immediate = 0,
        effects = 0,
        budgetHits = 0;
    for (ViewerState s : viewers.values())
      synchronized (s) {
        hidden += s.hidden.size();
        terrain += s.terrain.size();
        pending += s.pending.size();
        blocked += s.blockedBlocks + s.blockedEntities;
        restored += s.restoredBlocks;
        immediate += s.immediateBlocks;
        effects += s.immediateEffects;
        budgetHits += s.blockBudgetHits;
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
            + " | 实体阶段（含状态刷新） "
            + timing(entityTimes)
            + " | 方块/效果阶段 "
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
