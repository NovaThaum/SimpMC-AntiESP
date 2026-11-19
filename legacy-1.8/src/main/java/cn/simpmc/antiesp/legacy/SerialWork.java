package cn.simpmc.antiesp.legacy;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/** Bounded per-connection ordering; workers never hold a lock needed by the tick thread. */
final class SerialWork {
  private final Executor executor;
  private final ArrayDeque<Runnable> pending = new ArrayDeque<>();
  private boolean running, closed;

  SerialWork(Executor executor) {
    this.executor = executor;
  }

  synchronized boolean submit(Runnable task) {
    if (closed || pending.size() >= 2048) return false;
    pending.add(task);
    if (!running) {
      running = true;
      try {
        executor.execute(this::drain);
      } catch (RejectedExecutionException ex) {
        pending.remove(task);
        running = false;
        return false;
      }
    }
    return true;
  }

  private void drain() {
    for (; ; ) {
      Runnable task;
      synchronized (this) {
        task = pending.poll();
        if (task == null) {
          running = false;
          return;
        }
      }
      try {
        task.run();
      } catch (Throwable error) {
        /* Each task owns failure and buffer cleanup. */
      }
    }
  }

  synchronized void close() {
    closed = true;
  }
}
