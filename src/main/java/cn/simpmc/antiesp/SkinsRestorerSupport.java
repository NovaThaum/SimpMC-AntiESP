package cn.simpmc.antiesp;

import java.lang.reflect.Method;
import java.util.Base64;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/** Optional public API bridge. No SkinsRestorer classes are linked or bundled. */
final class SkinsRestorerSupport {
  private final Object mineSkin;
  private final Method generate, responseProperty, value, signature;
  private final Object classic, slim;

  private SkinsRestorerSupport(
      Object mineSkin,
      Method generate,
      Method responseProperty,
      Method value,
      Method signature,
      Object classic,
      Object slim) {
    this.mineSkin = mineSkin;
    this.generate = generate;
    this.responseProperty = responseProperty;
    this.value = value;
    this.signature = signature;
    this.classic = classic;
    this.slim = slim;
  }

  static SkinsRestorerSupport load(AntiEspPlugin plugin, SkinProtection protection) {
    Plugin installed = Bukkit.getPluginManager().getPlugin("SkinsRestorer");
    if (installed == null || !installed.isEnabled()) return null;
    try {
      ClassLoader loader = installed.getClass().getClassLoader();
      Class<?> apiType = Class.forName("net.skinsrestorer.api.SkinsRestorer", false, loader);
      Object api =
          Class.forName("net.skinsrestorer.api.SkinsRestorerProvider", false, loader)
              .getMethod("get")
              .invoke(null);
      Class<?> property =
          Class.forName("net.skinsrestorer.api.property.SkinProperty", false, loader);
      Class<?> variant = Class.forName("net.skinsrestorer.api.property.SkinVariant", false, loader);
      Class<?> mineSkin =
          Class.forName("net.skinsrestorer.api.connections.MineSkinAPI", false, loader);
      Class<?> response =
          Class.forName("net.skinsrestorer.api.connections.model.MineSkinResponse", false, loader);
      var support =
          new SkinsRestorerSupport(
              apiType.getMethod("getMineSkinAPI").invoke(api),
              mineSkin.getMethod("genSkin", String.class, variant),
              response.getMethod("getProperty"),
              property.getMethod("getValue"),
              property.getMethod("getSignature"),
              variant.getField("CLASSIC").get(null),
              variant.getField("SLIM").get(null));
      Class<?> event = Class.forName("net.skinsrestorer.api.event.SkinApplyEvent", false, loader);
      Method get = event.getMethod("getProperty");
      Method set = event.getMethod("setProperty", property);
      Method cancelled = event.getMethod("isCancelled");
      Method of = property.getMethod("of", String.class, String.class);
      Consumer<Object> listener =
          change -> {
            if (!protection.enabled()) return;
            try {
              if (Boolean.TRUE.equals(cancelled.invoke(change))) return;
              Object original = get.invoke(change);
              SkinTexture source = support.texture(original);
              SkinTexture checked = protection.checked(source);
              if (checked != null && !checked.equals(source))
                set.invoke(change, of.invoke(null, checked.value(), checked.signature()));
            } catch (ReflectiveOperationException | RuntimeException ex) {
              protection.bridgeFailure(ex);
            }
          };
      Object bus = apiType.getMethod("getEventBus").invoke(api);
      Class.forName("net.skinsrestorer.api.event.EventBus", false, loader)
          .getMethod("subscribe", Object.class, Class.class, Consumer.class)
          .invoke(bus, plugin, event, listener);
      plugin.getLogger().info("SkinsRestorer skin apply event / MineSkin API connected.");
      return support;
    } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
      plugin
          .getLogger()
          .log(
              Level.WARNING,
              "SkinsRestorer API unavailable; using independent skin protection",
              ex);
      return null;
    }
  }

  SkinTexture generate(byte[] png, boolean isSlim) throws ReflectiveOperationException {
    Object response =
        generate.invoke(
            mineSkin,
            "data:image/png;base64," + Base64.getEncoder().encodeToString(png),
            isSlim ? slim : classic);
    return texture(responseProperty.invoke(response));
  }

  private SkinTexture texture(Object property) throws ReflectiveOperationException {
    return new SkinTexture((String) value.invoke(property), (String) signature.invoke(property));
  }
}
