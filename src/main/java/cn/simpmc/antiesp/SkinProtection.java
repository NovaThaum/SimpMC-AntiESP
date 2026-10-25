package cn.simpmc.antiesp;

import com.destroystokyo.paper.profile.ProfileProperty;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import org.bukkit.entity.Player;

/** Shared by packet callbacks and SkinsRestorer; all profile writes happen on the main thread. */
final class SkinProtection implements AutoCloseable {
  static final int CACHE_LIMIT = 256;
  static final int WORK_LIMIT = 64;
  private final AntiEspPlugin plugin;
  private final Processor processor;
  private final ThreadPoolExecutor worker;
  private final Map<String, Cached> cache = new LinkedHashMap<>(16, .75f, true);
  private final Set<String> pending = new HashSet<>();
  private final AtomicBoolean bridgeWarned = new AtomicBoolean();
  private final SkinNetwork network = new SkinNetwork();
  private SkinsRestorerSupport skinsRestorer;
  private volatile boolean enabled;
  private volatile boolean closed;
  private volatile String apiKey = "";
  private long completed, repaired, failures, nextWarning;

  SkinProtection(AntiEspPlugin plugin) {
    this(plugin, null);
    skinsRestorer = SkinsRestorerSupport.load(plugin, this);
    configure();
  }

  SkinProtection(AntiEspPlugin plugin, Processor processor) {
    this.plugin = plugin;
    this.processor = processor == null ? this::process : processor;
    worker =
        new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(WORK_LIMIT),
            runnable -> {
              Thread thread = new Thread(runnable, "AntiESP-skins");
              thread.setDaemon(true);
              return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());
  }

  void configure() {
    apiKey = plugin.getConfig().getString("skins.mineskin-api-key", "").trim();
    enabled = plugin.getConfig().getBoolean("skins.fill-transparent", true);
  }

  boolean enabled() {
    return enabled && !closed;
  }

  /** Null means pending/unavailable. Never performs network or image work on the caller. */
  synchronized SkinTexture checked(SkinTexture source) {
    if (!enabled()) return null;
    String key = source.key();
    Cached result = cache.get(key);
    if (result != null && result.expires() > System.currentTimeMillis()) return result.texture();
    if (pending.contains(key) || pending.size() >= WORK_LIMIT) return null;
    pending.add(key);
    try {
      worker.execute(() -> check(key, source));
    } catch (RejectedExecutionException ex) {
      pending.remove(key);
    }
    return null;
  }

  private void check(String key, SkinTexture source) {
    SkinTexture result = source;
    boolean success = false;
    try {
      result = processor.process(source);
      if (result == null) throw new IllegalStateException("Missing processed skin");
      success = true;
    } catch (Exception ex) {
      warn(ex);
    } finally {
      synchronized (this) {
        pending.remove(key);
        if (!closed) {
          put(
              key,
              new Cached(result, System.currentTimeMillis() + (success ? 86400000L : 300000L)));
          if (success && !result.equals(source)) {
            put(result.key(), new Cached(result, System.currentTimeMillis() + 86400000L));
            repaired++;
          }
          completed++;
          if (!success) failures++;
        }
      }
    }
  }

  private void put(String key, Cached value) {
    cache.put(key, value);
    while (cache.size() > CACHE_LIMIT) cache.remove(cache.keySet().iterator().next());
  }

  private SkinTexture process(SkinTexture source) throws Exception {
    SkinTexture.Source texture = source.source();
    byte[] filled = SkinImage.fill(network.download(texture.url()), texture.slim());
    if (filled == null) return source;
    SkinTexture result =
        skinsRestorer != null
            ? skinsRestorer.generate(filled, texture.slim())
            : network.generate(filled, texture.slim(), apiKey);
    if (result.signature() == null || result.signature().isBlank())
      throw new IllegalStateException("Skin service returned an unsigned texture");
    // Do not cache an API response as safe until the returned image has been checked too.
    var generated = result.source();
    if (generated.slim() != texture.slim()
        || SkinImage.fill(network.download(generated.url()), generated.slim()) != null)
      throw new IllegalStateException(
          "Generated skin still has transparent base pixels or wrong model");
    return result;
  }

  void pulse(Iterable<? extends Player> players) {
    if (!enabled()) return;
    for (Player player : players) {
      var profile = player.getPlayerProfile();
      ProfileProperty original =
          profile.getProperties().stream()
              .filter(p -> p.getName().equals("textures"))
              .findFirst()
              .orElse(null);
      if (original == null) continue;
      try {
        SkinTexture source = new SkinTexture(original.getValue(), original.getSignature());
        SkinTexture result = checked(source);
        if (result == null || result.equals(source)) continue;
        // The source was read this pulse, so a completed old job cannot replace a newer /skin.
        profile.setProperty(new ProfileProperty("textures", result.value(), result.signature()));
        player.setPlayerProfile(profile);
      } catch (RuntimeException ex) {
        warn(ex);
      }
    }
  }

  boolean rewrite(WrapperPlayServerPlayerInfoUpdate packet) {
    if (!enabled()
        || !packet.getActions().contains(WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER))
      return false;
    var entries = new ArrayList<>(packet.getEntries());
    boolean changed = false;
    for (int i = 0; i < entries.size(); i++) {
      var entry = entries.get(i);
      var profile = entry.getGameProfile();
      if (profile == null) continue;
      var properties = new ArrayList<>(profile.getTextureProperties());
      boolean replaced = false;
      for (int j = 0; j < properties.size(); j++) {
        var property = properties.get(j);
        if (!property.getName().equals("textures")) continue;
        try {
          SkinTexture source = new SkinTexture(property.getValue(), property.getSignature());
          SkinTexture result = checked(source);
          if (result == null || result.equals(source)) continue;
          properties.set(j, new TextureProperty("textures", result.value(), result.signature()));
          replaced = true;
        } catch (IllegalArgumentException ex) {
          warn(ex);
        }
      }
      if (replaced) {
        var copy = new WrapperPlayServerPlayerInfoUpdate.PlayerInfo(entry);
        copy.setGameProfile(new UserProfile(profile.getUUID(), profile.getName(), properties));
        entries.set(i, copy);
        changed = true;
      }
    }
    if (changed) packet.setEntries(entries);
    return changed;
  }

  synchronized String status() {
    return "皮肤填黑: "
        + (enabled() ? "启用" : "关闭")
        + " | 待处理: "
        + pending.size()
        + "/"
        + WORK_LIMIT
        + " | 缓存: "
        + cache.size()
        + "/"
        + CACHE_LIMIT
        + " | 已检查/修复/失败: "
        + completed
        + "/"
        + repaired
        + "/"
        + failures
        + " | 签名: "
        + (skinsRestorer != null ? "SkinsRestorer" : "MineSkin");
  }

  void bridgeFailure(Exception ex) {
    if (bridgeWarned.compareAndSet(false, true))
      plugin.getLogger().log(Level.WARNING, "SkinsRestorer skin event failed", ex);
  }

  private synchronized void warn(Exception ex) {
    long now = System.currentTimeMillis();
    if (plugin != null && !closed && now >= nextWarning) {
      nextWarning = now + 60000;
      // Never log texture payloads, API keys, image data or exception messages containing them.
      plugin
          .getLogger()
          .warning(
              "Skin check/signing failed ("
                  + ex.getClass().getSimpleName()
                  + "); original retained, retry after 5 minutes. Check MineSkin access/API key.");
    }
  }

  @Override
  public synchronized void close() {
    closed = true;
    enabled = false;
    worker.shutdownNow();
    pending.clear();
    cache.clear();
  }

  interface Processor {
    SkinTexture process(SkinTexture source) throws Exception;
  }

  private record Cached(SkinTexture texture, long expires) {}
}
