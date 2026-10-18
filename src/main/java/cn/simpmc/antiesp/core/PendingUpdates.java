package cn.simpmc.antiesp.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiFunction;

/** Caller serializes access. Coalescing and round-robin retries avoid starvation. */
public final class PendingUpdates<T> {
  private final LinkedHashMap<BlockPos, T> entries = new LinkedHashMap<>();
  private final int limit;

  public PendingUpdates(int limit) {
    this.limit = limit;
  }

  public boolean merge(BlockPos pos, T value, BiFunction<T, T, T> merge) {
    if (!entries.containsKey(pos) && entries.size() >= limit) return false;
    entries.merge(pos, value, merge);
    return true;
  }

  public Map.Entry<BlockPos, T> poll() {
    var it = entries.entrySet().iterator();
    if (!it.hasNext()) return null;
    var e = it.next();
    var copy = Map.entry(e.getKey(), e.getValue());
    it.remove();
    return copy;
  }

  public void removeChunk(long key) {
    entries.keySet().removeIf(p -> p.chunkKey() == key);
  }

  public T remove(BlockPos pos) {
    return entries.remove(pos);
  }

  public void clear() {
    entries.clear();
  }

  public boolean contains(BlockPos pos) {
    return entries.containsKey(pos);
  }

  public int size() {
    return entries.size();
  }
}
