package demo.perf.thread;

import demo.perf.Scenario;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Scenario: 16 threads all contend on a single synchronized method (global counter).
 * Threads spend most time waiting to acquire the monitor, not doing work.
 *
 * JFR view: Thread / Monitor Events → jdk.JavaMonitorWait, jdk.JavaMonitorEnter
 *           Thread Activity: threads in BLOCKED state most of the time.
 *           Lock Instances: the Counter object address will dominate.
 *
 * Fix A: AtomicLong.incrementAndGet() — single CAS, no blocking.
 * Fix B: LongAdder — even lower contention under very high parallelism.
 */
public class LockContention implements Scenario {

    static class Counter {
        private long value = 0;
        // BAD: synchronized on entire object
        synchronized void increment() { value++; }
        synchronized long get() { return value; }
    }

    @Override public String name() { return "lock-contention"; }

    @Override public String description() {
        return "16 threads hammering one synchronized counter — threads mostly BLOCKED";
    }

    @Override public String jfrHint() {
        return """
            JFR → Threads: open the Thread Activity view (Timeline).
            You'll see 16 threads, most of them in BLOCKED state (orange/red).
            JFR → Monitor Events (jdk.JavaMonitorEnter): sort by duration.
            The longest waits will all show Counter.increment() at top of stack.
            JFR → Lock Instances: Counter@ address will have thousands of events.
            Fix: swap Counter to AtomicLong. All BLOCKED state disappears.
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[lock-contention] 16 threads, 1 synchronized counter, 15 seconds...");
        Counter counter = new Counter();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        long deadline = System.currentTimeMillis() + 15_000;

        for (int t = 0; t < 16; t++) {
            pool.submit(() -> {
                while (System.currentTimeMillis() < deadline) {
                    counter.increment(); // all 16 threads pile up here
                }
            });
        }
        pool.shutdown();
        pool.awaitTermination(20, TimeUnit.SECONDS);
        System.out.println("[lock-contention] final count=" + counter.get());
    }
}
