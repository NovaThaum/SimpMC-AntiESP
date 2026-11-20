package cn.simpmc.antiesp.legacy;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

class SerialWorkTest {
  @Test
  void busyConnectionYieldsToAnotherReadyConnectionWithoutReordering() {
    ArrayDeque<Runnable> scheduled = new ArrayDeque<>();
    SerialWork busy = new SerialWork(scheduled::addLast);
    SerialWork other = new SerialWork(scheduled::addLast);
    List<Integer> order = new ArrayList<>();
    for (int i = 0; i < 100; i++) {
      int value = i;
      busy.submit(() -> order.add(value));
    }
    other.submit(() -> order.add(-1));
    scheduled.removeFirst().run();
    assertEquals(32, order.size());
    scheduled.removeFirst().run();
    assertEquals(-1, order.getLast());
    while (!scheduled.isEmpty()) scheduled.removeFirst().run();
    order.remove(Integer.valueOf(-1));
    assertEquals(java.util.stream.IntStream.range(0, 100).boxed().toList(), order);
  }

  @Test
  void rejectionDuringYieldStillDrainsAllOwnedTasks() {
    List<Runnable> scheduled = new ArrayList<>();
    SerialWork work = new SerialWork(task -> {
      if (!scheduled.isEmpty()) throw new RejectedExecutionException();
      scheduled.add(task);
    });
    int[] completed = {0};
    for (int i = 0; i < 100; i++) work.submit(() -> completed[0]++);
    work.close();
    scheduled.getFirst().run();
    assertEquals(100, completed[0]);
  }

  @Test
  void tasksRunInConnectionOrderAndCloseStillDrainsOwnedBuffers() {
    List<Runnable> scheduled = new ArrayList<>();
    SerialWork work = new SerialWork(scheduled::add);
    List<Integer> actual = new ArrayList<>();
    assertTrue(work.submit(() -> actual.add(1)));
    assertTrue(work.submit(() -> actual.add(2)));
    work.close();
    assertFalse(work.submit(() -> actual.add(3)));
    assertEquals(1, scheduled.size());
    scheduled.getFirst().run();
    assertEquals(List.of(1, 2), actual);
  }

  @Test
  void connectionQueueAndExecutorRejectionAreBounded() {
    SerialWork work = new SerialWork(task -> {});
    for (int i = 0; i < 2048; i++) assertTrue(work.submit(() -> {}));
    assertFalse(work.submit(() -> {}));
    assertFalse(
        new SerialWork(
                task -> {
                  throw new RejectedExecutionException();
                })
            .submit(() -> {}));
  }

  @Test
  void maintenanceCanRefreshVisibilityBetweenChunkJobsWithoutReorderingPackets() {
    List<Runnable> scheduled = new ArrayList<>();
    SerialWork work = new SerialWork(scheduled::add);
    List<Integer> order = new ArrayList<>();
    work.submit(() -> order.add(1));
    work.submit(() -> order.add(2));
    work.submitMaintenance(() -> order.add(0));
    scheduled.getFirst().run();
    assertEquals(List.of(0, 1, 2), order);
  }

  @Test
  void workRunsOffSubmittingThread() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      SerialWork work = new SerialWork(pool);
      Thread caller = Thread.currentThread();
      CountDownLatch complete = new CountDownLatch(1);
      List<Integer> actual = Collections.synchronizedList(new ArrayList<>());
      for (int i = 0; i < 100; i++) {
        int value = i;
        assertTrue(
            work.submit(
                () -> {
                  assertNotSame(caller, Thread.currentThread());
                  actual.add(value);
                }));
      }
      assertTrue(work.submit(complete::countDown));
      assertTrue(complete.await(5, TimeUnit.SECONDS));
      assertEquals(java.util.stream.IntStream.range(0, 100).boxed().toList(), actual);
    } finally {
      pool.shutdownNow();
    }
  }
}
