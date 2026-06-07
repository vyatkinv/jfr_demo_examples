package demo.perf.thread;

import demo.perf.Scenario;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Scenario: Thread pool with 2 threads processing 500 tasks that each take 100ms.
 * Tasks queue up — latency grows linearly with queue depth.
 * In production: HTTP thread pool exhaustion → 503 / request timeouts.
 *
 * JFR view: jdk.ThreadPark / jdk.ThreadSleep: most tasks spend 99% waiting in queue.
 *           Thread Activity: only 2 threads ever RUNNING, others sleeping.
 *           Latency histogram (if you add custom events) shows P99 >> P50.
 *
 * Fix A: increase pool size to match workload concurrency.
 * Fix B: async/reactive design — don't block threads during I/O wait.
 * Fix C: bounded queue + backpressure — reject early instead of queuing unboundedly.
 */
public class ThreadStarvation implements Scenario {

    @Override public String name() { return "thread-starvation"; }

    @Override public String description() {
        return "Pool of 2 threads, 500 tasks × 100ms each — queue depth explodes";
    }

    @Override public String jfrHint() {
        return """
            JFR → Thread Activity: exactly 2 threads RUNNING at any time.
            The other ~498 logical tasks don't even have threads — they're queued.
            Watch first-task vs last-task wall-clock start time: difference = queue wait.
            In production this manifests as: P50=100ms, P99=25000ms (500 tasks × 50ms avg wait).
            Fix: pool size = (tasks in flight) or use CompletableFuture + async I/O.
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[thread-starvation] 500 tasks × 100ms, pool size=2...");
        ExecutorService pool = Executors.newFixedThreadPool(2); // way too small
        AtomicLong totalWait = new AtomicLong();
        AtomicInteger completed = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(500);
        long submitTime = System.currentTimeMillis();

        for (int i = 0; i < 500; i++) {
            final long queued = System.currentTimeMillis();
            pool.submit(() -> {
                long waited = System.currentTimeMillis() - queued;
                totalWait.addAndGet(waited);
                try {
                    Thread.sleep(100); // simulate I/O or DB query
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                completed.incrementAndGet();
                done.countDown();
            });
        }

        // Print queue depth every second
        while (!done.await(1, TimeUnit.SECONDS)) {
            System.out.printf("[thread-starvation] completed=%d/500, elapsed=%ds%n",
                completed.get(), (System.currentTimeMillis() - submitTime) / 1000);
        }

        pool.shutdown();
        System.out.printf("[thread-starvation] all done. avg queue wait = %d ms%n",
            totalWait.get() / 500);
    }
}
