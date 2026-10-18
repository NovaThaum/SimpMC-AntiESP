package cn.simpmc.antiesp.core;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class DurationSamplesTest {
  @Test
  void emptyAndWrappedWindowsReportOnlyRecentValuesButRetainTotal() {
    DurationSamples samples = new DurationSamples(3);
    assertEquals(0, samples.snapshot().samples());
    samples.add(900_000);
    samples.add(1_000);
    samples.add(2_000);
    samples.add(3_000);
    var snapshot = samples.snapshot();
    assertEquals(4, snapshot.totalCount());
    assertEquals(3, snapshot.samples());
    assertEquals(2, snapshot.averageMicros());
    assertEquals(3, snapshot.maxMicros());
    assertEquals(3, snapshot.p95Micros());
  }

  @Test
  void percentileDoesNotSortOrCorruptTheLiveRing() {
    DurationSamples samples = new DurationSamples(20);
    for (int i = 20; i > 0; i--) samples.add(i * 1000L);
    assertEquals(19, samples.snapshot().p95Micros());
    samples.add(0);
    assertEquals(19, samples.snapshot().maxMicros());
    assertEquals(18, samples.snapshot().p95Micros());
  }
}
