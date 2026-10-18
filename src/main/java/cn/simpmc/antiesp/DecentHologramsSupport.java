package cn.simpmc.antiesp;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/** Looks up packet-only hologram IDs through DecentHolograms' public API. */
final class DecentHologramsSupport {
  private final AntiEspPlugin plugin;
  private final Method holograms, size, page, hasEntity;
  private final AtomicBoolean warned = new AtomicBoolean();

  private DecentHologramsSupport(
      AntiEspPlugin plugin, Method holograms, Method size, Method page, Method hasEntity) {
    this.plugin = plugin;
    this.holograms = holograms;
    this.size = size;
    this.page = page;
    this.hasEntity = hasEntity;
  }

  static DecentHologramsSupport load(AntiEspPlugin plugin) {
    Plugin decent = Bukkit.getPluginManager().getPlugin("DecentHolograms");
    if (decent == null || !decent.isEnabled()) return null;
    try {
      ClassLoader loader = decent.getClass().getClassLoader();
      Class<?> lineOwner = Class.forName("eu.decentsoftware.holograms.api.holograms.Hologram", false, loader);
      Class<?> pageOwner = Class.forName("eu.decentsoftware.holograms.api.holograms.HologramPage", false, loader);
      var support = new DecentHologramsSupport(
          plugin, lineOwner.getMethod("getCachedHolograms"),
          lineOwner.getMethod("size"), lineOwner.getMethod("getPage", int.class),
          pageOwner.getMethod("hasEntity", int.class));
      plugin.getLogger().info("DecentHolograms packet-only hologram IDs are protected and allowed.");
      return support;
    } catch (ReflectiveOperationException | RuntimeException ex) {
      plugin.getLogger().log(Level.WARNING, "DecentHolograms API unavailable; unknown armor stands remain blocked", ex);
      return null;
    }
  }

  boolean contains(int entityId) {
    try {
      for (Object hologram : (Collection<?>) holograms.invoke(null)) {
        int pages = (Integer) size.invoke(hologram);
        for (int i = 0; i < pages; i++) {
          Object current = page.invoke(hologram, i);
          if (current != null && Boolean.TRUE.equals(hasEntity.invoke(current, entityId))) return true;
        }
      }
      return false;
    } catch (ReflectiveOperationException | RuntimeException ex) {
      if (warned.compareAndSet(false, true))
        plugin.getLogger().log(Level.WARNING, "DecentHolograms ID lookup failed; unknown armor stands remain blocked", ex);
      return false;
    }
  }
}
