package cn.simpmc.antiesp;

import cn.simpmc.antiesp.core.BlockPos;
import cn.simpmc.antiesp.core.PendingUpdates;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import java.util.*;

/** Worker-owned mutable state, with volatile publications and a main-thread Paper claim set. */
final class ViewerState {
  volatile Observation observation;
  SerialWork work;
  volatile boolean closed;
  volatile boolean overloaded;
  volatile String overloadReason = "visibility task or packet failure";

  void overload(String reason) {
    overloadReason = reason;
    overloaded = true;
  }

  final java.util.concurrent.atomic.AtomicBoolean scheduled =
      new java.util.concurrent.atomic.AtomicBoolean();
  final java.util.concurrent.atomic.AtomicLong pendingBytes =
      new java.util.concurrent.atomic.AtomicLong();
  final java.util.concurrent.ConcurrentLinkedQueue<Claim> claims =
      new java.util.concurrent.ConcurrentLinkedQueue<>();
  volatile Set<UUID> claimed = Set.of();
  final Set<UUID> paperHidden = new HashSet<>(); // main thread only
  volatile Report report = new Report(0, 0, 0, 0, 0, 0, 0, 0);

  record Claim(UUID world, UUID target, boolean hide) {}

  record Report(
      int hidden,
      int terrain,
      int pending,
      long blocked,
      long restored,
      long immediate,
      long effects,
      long budgetHits) {}

  void publishReport() {
    report =
        new Report(
            hidden.size(),
            terrain.size(),
            pending.size(),
            blockedEntities + blockedBlocks,
            restoredBlocks,
            immediateBlocks,
            immediateEffects,
            blockBudgetHits);
  }

  int packetMinY, packetHeight;
  UUID world;
  volatile User connection;
  boolean ready, bypass, awaitingWorld;
  int viewChunks;
  Set<UUID> allowed = Set.of();
  final Set<UUID> hidden = new HashSet<>();
  final Set<UUID> suppressedSpawns = new HashSet<>();
  final Set<Integer> packetInvisible = new HashSet<>();
  final Set<Integer> presentationEntities = new HashSet<>();
  final Map<Integer, UUID> knownEntities = new HashMap<>();
  final Map<Integer, VirtualPresentation> virtual = new HashMap<>();
  final Map<UUID, Long> lastSeen = new HashMap<>();
  final Map<BlockPos, Long> knownChanges = new LinkedHashMap<>();
  final PendingUpdates<Update> pending;
  final ChunkPrivacy terrain;
  final ArrayDeque<Transient> effects = new ArrayDeque<>();
  long blockedEntities,
      blockedBlocks,
      restoredBlocks,
      immediateBlocks,
      immediateEffects,
      blockBudgetHits;
  long immediateCheckTick = -1;
  int immediateChecks;
  int pendingChecksRemaining;
  double lastEyeX = Double.NaN, lastEyeY = Double.NaN, lastEyeZ = Double.NaN;

  ViewerState(UUID world, int limit) {
    this(world, limit, new ChunkPrivacy());
  }

  ViewerState(UUID world, int limit, ChunkPrivacy terrain) {
    this.terrain = terrain;
    this.world = world;
    pending = new PendingUpdates<>(limit);
  }

  void resetBlocks() {
    terrain.clear();
    pending.clear();
    effects.clear();
    knownChanges.clear();
    pendingChecksRemaining = 0;
    lastEyeX = lastEyeY = lastEyeZ = Double.NaN;
    immediateCheckTick = -1;
    immediateChecks = 0;
  }

  void resetDimension() {
    resetBlocks();
    allowed = Set.of();
    packetInvisible.clear();
    presentationEntities.clear();
    knownEntities.clear();
    virtual.clear();
    awaitingWorld = true;
  }

  void queue(BlockPos pos, Update value) {
    if (!pending.merge(pos, value, Update::merge))
      overload("pending block updates reached capacity");
    invalidateBlocks();
  }

  void requeue(BlockPos pos, Update value) {
    if (!pending.merge(pos, value, Update::merge))
      overload("pending block updates reached capacity");
  }

  void invalidateBlocks() {
    pendingChecksRemaining = pending.size();
  }

  void updateEye(double x, double y, double z) {
    if (x == lastEyeX && y == lastEyeY && z == lastEyeZ) return;
    lastEyeX = x;
    lastEyeY = y;
    lastEyeZ = z;
    invalidateBlocks();
  }

  void markKnownChange(BlockPos pos, long now) {
    knownChanges.put(pos, now + 300_000_000L);
    if (knownChanges.size() > 64) knownChanges.remove(knownChanges.keySet().iterator().next());
  }

  boolean recentOwnChange(BlockPos pos, long now) {
    Long expires = knownChanges.get(pos);
    return expires != null && now <= expires;
  }

  void expireKnownChanges(long now) {
    knownChanges.values().removeIf(expires -> now > expires);
  }

  void effect(BlockPos pos, PacketWrapper<?> packet) {
    if (effects.size() < 1024) effects.addLast(new Transient(pos, packet, System.nanoTime()));
  }

  record Transient(BlockPos pos, PacketWrapper<?> packet, long created) {}

  record Update(PacketWrapper<?> block, PacketWrapper<?> tile) {
    static Update merge(Update old, Update next) {
      return next.block != null
          ? next
          : new Update(old.block, next.tile != null ? next.tile : old.tile);
    }
  }
}
