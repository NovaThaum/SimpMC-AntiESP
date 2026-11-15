package cn.simpmc.antiesp;

import static org.junit.jupiter.api.Assertions.*;

import cn.simpmc.antiesp.core.BlockPos;
import java.lang.reflect.Proxy;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.junit.jupiter.api.Test;

class VisibilityTest {
  private final World world = proxy(World.class, (method) -> null);

  private Player target(double x, double height) {
    return proxy(
        Player.class,
        method ->
            switch (method) {
              case "getWorld" -> world;
              case "getLocation" -> new Location(world, x, 80, .5);
              case "getBoundingBox" -> new BoundingBox(x - .3, 80, .2, x + .3, 80 + height, .8);
              default -> null;
            });
  }

  @Test
  void ordinaryMobAndItemUseTheSameOcclusionAndRangeAsPlayers() {
    Entity mob =
        proxy(
            Entity.class,
            method ->
                switch (method) {
                  case "getWorld" -> world;
                  case "getLocation" -> new Location(world, 4.5, 80, .5);
                  case "getBoundingBox" -> new BoundingBox(4.2, 80, .2, 4.8, 81.8, .8);
                  default -> null;
                });
    Entity item =
        proxy(
            Entity.class,
            method ->
                switch (method) {
                  case "getWorld" -> world;
                  case "getLocation" -> new Location(world, 4.5, 80, .5);
                  case "getBoundingBox" -> new BoundingBox(4.4, 80, .4, 4.6, 80.25, .6);
                  default -> null;
                });
    var wall = new Visibility(world, new Location(world, .5, 81.62, .5), (x, y, z) -> x == 2);
    var open = new Visibility(world, new Location(world, .5, 81.62, .5), (x, y, z) -> false);
    assertFalse(wall.entity(mob));
    assertFalse(wall.entity(item));
    assertTrue(open.entity(mob));
    assertTrue(open.entity(item));
    assertFalse(open.block(new BlockPos(600, 80, 0)));
  }

  @Test
  void distantVisiblePlayerAndBlockAreNotHiddenByRadius() {
    Visibility visibility =
        new Visibility(world, new Location(world, .5, 81.62, .5), (x, y, z) -> false);
    assertTrue(visibility.player(target(180.5, 1.8)));
    assertTrue(visibility.block(new BlockPos(180, 81, 0)));
  }

  @Test
  void distantOcclusionStillProtectsPlayersAndBlocks() {
    Visibility visibility =
        new Visibility(world, new Location(world, .5, 81.62, .5), (x, y, z) -> x == 90);
    assertFalse(visibility.player(target(180.5, 1.8)));
    assertFalse(visibility.block(new BlockPos(180, 81, 0)));
  }

  @Test
  void shortSwimmingAndCrouchingBoundsAreVisibleThroughLowOpening() {
    Visibility visibility =
        new Visibility(world, new Location(world, .5, 80.4, .5), (x, y, z) -> x == 2 && y >= 81);
    assertTrue(visibility.player(target(4.5, .6)));
    assertTrue(visibility.player(target(4.5, 1.5)));
  }

  @Test
  void completelyCoveredNearbyPlayerRemainsHidden() {
    Visibility visibility =
        new Visibility(world, new Location(world, .5, 81.62, .5), (x, y, z) -> x == 1);
    assertFalse(visibility.player(target(2.5, 1.8)));
  }

  @Test
  void partialExposureAtCornerIsVisible() {
    Visibility visibility =
        new Visibility(world, new Location(world, .5, 81.62, .5), (x, y, z) -> x == 2 && z >= 1);
    assertTrue(visibility.player(target(4.5, 1.8)));
  }

  @Test
  void thinHeadExposureIsVisibleWithoutExpandedBounds() {
    Visibility visibility =
        new Visibility(world, new Location(world, .5, 82.01, .5), (x, y, z) -> x == 1 && y < 82);
    assertTrue(visibility.player(target(2.5, 2.02)));
    assertFalse(visibility.player(target(2.5, 1.95)));
  }

  @Test
  void boxExpansionMustNotRevealStillCoveredBodyAtCorner() {
    Visibility visibility =
        new Visibility(world, new Location(world, .5, 81, -.3), (x, y, z) -> x == 1 && z >= 0);
    assertFalse(visibility.player(target(2.5, 1.8)));
  }

  private static <T> T proxy(Class<T> type, java.util.function.Function<String, Object> result) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(), new Class<?>[] {type}, (p, m, a) -> result.apply(m.getName())));
  }
}
