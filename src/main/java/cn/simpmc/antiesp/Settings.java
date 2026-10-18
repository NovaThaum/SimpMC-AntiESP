package cn.simpmc.antiesp;

import java.util.Set;
import org.bukkit.configuration.file.FileConfiguration;

record Settings(
    Set<String> excludedWorlds,
    boolean players,
    int interval,
    int hideDelay,
    boolean waypoints,
    boolean blocks,
    int checks,
    int blockBudgetMicros,
    int pendingLimit,
    String overloadMessage) {
  static Settings read(FileConfiguration c) {
    return new Settings(
        Set.copyOf(c.getStringList("excluded-worlds")),
        c.getBoolean("players.enabled", true),
        integer(c, "players.check-interval-ticks", 1, 1, 20),
        integer(c, "players.hide-delay-ticks", 0, 0, 20),
        c.getBoolean("players.block-waypoints", true),
        c.getBoolean("blocks.enabled", true),
        integer(c, "blocks.checks-per-tick", 256, 1, 8192),
        integer(c, "blocks.max-work-micros-per-player", 1500, 100, 10000),
        integer(c, "blocks.max-pending-per-player", 32768, 256, 262144),
        c.getString("blocks.overload-message", "防透视同步队列超限，请重新连接服务器。"));
  }

  private static int integer(FileConfiguration c, String k, int d, int lo, int hi) {
    return Math.clamp(c.getInt(k, d), lo, hi);
  }
}
