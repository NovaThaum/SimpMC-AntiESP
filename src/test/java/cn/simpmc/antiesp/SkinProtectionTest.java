package cn.simpmc.antiesp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class SkinProtectionTest {
  @Test
  void disabledNeverQueuesWork() {
    var plugin = plugin();
    plugin.getConfig().set("skins.fill-transparent", false);
    var calls = new AtomicInteger();
    try (var protection =
        new SkinProtection(
            plugin,
            source -> {
              calls.incrementAndGet();
              return source;
            })) {
      protection.configure();
      assertNull(protection.checked(new SkinTexture("skin", "sig")));
      assertEquals(0, calls.get());
      assertTrue(protection.status().contains("0/64"));
    }
  }

  private AntiEspPlugin plugin() {
    var plugin = mock(AntiEspPlugin.class);
    var config = new YamlConfiguration();
    config.set("skins.fill-transparent", true);
    when(plugin.getConfig()).thenReturn(config);
    when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getAnonymousLogger());
    return plugin;
  }

  @Test
  void workIsOffThreadDeduplicatedAndLimitedAndCloseReleasesState() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var calls = new AtomicInteger();
    Thread caller = Thread.currentThread();
    try (var protection =
        new SkinProtection(
            plugin(),
            source -> {
              assertNotSame(caller, Thread.currentThread());
              calls.incrementAndGet();
              started.countDown();
              release.await();
              return source;
            })) {
      protection.configure();
      var first = new SkinTexture("first", "sig");
      protection.checked(first);
      assertTrue(started.await(5, TimeUnit.SECONDS));
      for (int i = 0; i < 100; i++) protection.checked(first);
      for (int i = 0; i < 200; i++) protection.checked(new SkinTexture("skin" + i, "sig"));
      assertTrue(protection.status().contains("64/64"));
      assertEquals(1, calls.get());
      release.countDown();
      await(() -> protection.checked(first) != null);
      protection.close();
      assertTrue(protection.status().contains("0/64"));
      assertTrue(protection.status().contains("0/256"));
      assertNull(protection.checked(first));
    } finally {
      release.countDown();
    }
  }

  @Test
  void completedOldSkinCannotOverwriteNewSelection() throws Exception {
    var old = new SkinTexture("old", "sig");
    var repaired = new SkinTexture("fixed", "signed");
    try (var protection =
        new SkinProtection(plugin(), source -> source.equals(old) ? repaired : source)) {
      protection.configure();
      protection.checked(old);
      await(() -> repaired.equals(protection.checked(old)));
      var player = mock(Player.class);
      var profile = mock(PlayerProfile.class);
      when(player.getPlayerProfile()).thenReturn(profile);
      when(profile.getProperties())
          .thenReturn(Set.of(new ProfileProperty("textures", "new", "sig")));
      protection.pulse(List.of(player));
      verify(player, never()).setPlayerProfile(any());
      when(profile.getProperties())
          .thenReturn(Set.of(new ProfileProperty("textures", "old", "sig")));
      protection.pulse(List.of(player));
      verify(profile)
          .setProperty(
              argThat(p -> p.getValue().equals("fixed") && p.getSignature().equals("signed")));
      verify(player).setPlayerProfile(profile);
    }
  }

  @Test
  void rewritesOnlyTexturePropertyWithoutMutatingSharedProfileOrTabFields() throws Exception {
    var source = new SkinTexture("original", "sig");
    var repaired = new SkinTexture("fixed", "signed");
    try (var protection = new SkinProtection(plugin(), ignored -> repaired)) {
      protection.configure();
      protection.checked(source);
      await(() -> repaired.equals(protection.checked(source)));
      UUID id = UUID.randomUUID();
      var profile =
          new UserProfile(
              id,
              "name",
              List.of(
                  new TextureProperty("textures", source.value(), source.signature()),
                  new TextureProperty("extra", "keep", null)));
      var entry = new WrapperPlayServerPlayerInfoUpdate.PlayerInfo(profile);
      entry.setLatency(123);
      entry.setListed(true);
      entry.setShowHat(false);
      entry.setListOrder(7);
      var packet = mock(WrapperPlayServerPlayerInfoUpdate.class);
      when(packet.getActions())
          .thenReturn(java.util.EnumSet.of(WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER));
      when(packet.getEntries()).thenReturn(List.of(entry));
      assertTrue(protection.rewrite(packet));
      var captor = org.mockito.ArgumentCaptor.forClass(List.class);
      verify(packet).setEntries(captor.capture());
      var result = (WrapperPlayServerPlayerInfoUpdate.PlayerInfo) captor.getValue().getFirst();
      assertEquals(id, result.getProfileId());
      assertEquals("name", result.getGameProfile().getName());
      assertEquals(123, result.getLatency());
      assertTrue(result.isListed());
      assertFalse(result.isShowHat());
      assertEquals(7, result.getListOrder());
      assertEquals("fixed", result.getGameProfile().getTextureProperties().getFirst().getValue());
      assertEquals("keep", result.getGameProfile().getTextureProperties().get(1).getValue());
      assertEquals("original", profile.getTextureProperties().getFirst().getValue());
      when(packet.getActions())
          .thenReturn(
              java.util.EnumSet.of(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LATENCY));
      assertFalse(protection.rewrite(packet));
    }
  }

  @Test
  void failuresAreBackedOffAndLruStaysBounded() throws Exception {
    var calls = new AtomicInteger();
    try (var protection =
        new SkinProtection(
            plugin(),
            source -> {
              calls.incrementAndGet();
              if (source.value().equals("broken")) throw new java.io.IOException();
              return source;
            })) {
      protection.configure();
      var broken = new SkinTexture("broken", "sig");
      protection.checked(broken);
      await(() -> broken.equals(protection.checked(broken)));
      for (int i = 0; i < 20; i++) assertEquals(broken, protection.checked(broken));
      assertEquals(1, calls.get());
      for (int i = 0; i < 300; i++) {
        var source = new SkinTexture("skin" + i, "sig");
        protection.checked(source);
        await(() -> source.equals(protection.checked(source)));
      }
      assertTrue(protection.status().contains("256/256"));
    }
  }

  private static void await(java.util.function.BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) fail("Skin worker did not complete");
      Thread.sleep(5);
    }
  }
}
