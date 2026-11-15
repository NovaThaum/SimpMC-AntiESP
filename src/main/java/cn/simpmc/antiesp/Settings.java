package cn.simpmc.antiesp;

import java.util.Set;
import org.bukkit.configuration.file.FileConfiguration;

record Settings(
    Set<String> excludedWorlds,
    boolean entities,
    boolean waypoints,
    boolean blocks,
    int checks,
    int blockBudgetMicros,
    int pendingLimit,
    int terrainChecks,
    int terrainLimit,
    String overloadMessage) {
  static Settings read(FileConfiguration c) {
    return new Settings(
        Set.copyOf(c.getStringList("excluded-worlds")),
        c.getBoolean("entities.enabled", c.getBoolean("players.enabled", true)),
        c.getBoolean("players.block-waypoints", true),
        c.getBoolean("blocks.enabled", true),
        integer(c, "blocks.checks-per-tick", 256, 1, 8192),
        integer(c, "blocks.max-work-micros-per-player", 1500, 100, 10000),
        integer(c, "blocks.max-pending-per-player", 32768, 256, 262144),
        integer(c, "blocks.terrain-checks-per-tick", 32768, 256, 262144),
        integer(c, "blocks.max-terrain-chunks-per-player", 1024, 16, 8192),
        c.getString("blocks.overload-message", "防透视同步队列超限，请重新连接服务器。"));
  }

  private static int integer(FileConfiguration c, String k, int d, int lo, int hi) {
    return Math.clamp(c.getInt(k, d), lo, hi);
  }
}
