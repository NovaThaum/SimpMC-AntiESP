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
    return submit(task, false);
  }

  synchronized boolean submitMaintenance(Runnable task) {
    return submit(task, true);
  }

  private boolean submit(Runnable task, boolean maintenance) {
    if (closed || pending.size() >= 2048) return false;
    if (maintenance) pending.addFirst(task);
    else pending.addLast(task);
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
    int processed = 0;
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
      if (++processed >= 32) {
        synchronized (this) {
          if (pending.isEmpty()) {
            running = false;
            return;
          }
          try {
            executor.execute(this::drain);
            return;
          } catch (RejectedExecutionException ex) {
            // Shutdown or a full executor must not strand retained packet buffers.
            processed = 0;
          }
        }
      }
    }
  }

  synchronized void close() {
    closed = true;
  }
}
