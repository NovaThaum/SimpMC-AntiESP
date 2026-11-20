package cn.simpmc.antiesp.core;

import java.util.Arrays;

/** Main-thread rolling timings. Sorting happens only when an operator requests a report. */
public final class DurationSamples {
  private final long[] nanos;
  private int size, next;
  private long totalCount;

  public DurationSamples(int capacity) {
    if (capacity < 1) throw new IllegalArgumentException("capacity must be positive");
    nanos = new long[capacity];
  }

  public synchronized void add(long elapsedNanos) {
    nanos[next] = Math.max(0, elapsedNanos);
    next = (next + 1) % nanos.length;
    size = Math.min(size + 1, nanos.length);
    totalCount++;
  }

  public synchronized Snapshot snapshot() {
    if (size == 0) return new Snapshot(totalCount, 0, 0, 0, 0);
    long[] sorted = Arrays.copyOf(nanos, size);
    Arrays.sort(sorted);
    double average = Arrays.stream(sorted).average().orElse(0) / 1000.0;
    return new Snapshot(
        totalCount,
        size,
        average,
        sorted[(int) Math.ceil(size * .95) - 1] / 1000.0,
        sorted[size - 1] / 1000.0);
  }

  public record Snapshot(
      long totalCount, int samples, double averageMicros, double p95Micros, double maxMicros) {}
}
