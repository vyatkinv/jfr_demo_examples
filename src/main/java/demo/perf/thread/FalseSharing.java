package demo.perf.thread;

import demo.perf.Scenario;
import java.util.concurrent.*;

/**
 * Scenario: Two counters on adjacent memory locations share a CPU cache line (64 bytes).
 * When Thread-1 writes counter[0] and Thread-2 writes counter[1], the CPU must
 * invalidate and re-fetch the ENTIRE cache line on every write — despite no logical conflict.
 * This is "false sharing" — sharing of cache infrastructure, not data.
 *
 * JFR view: Method Profiling → both increment methods appear hot even though
 *           each thread only touches its own counter.
 *           CPU perf counters (if enabled): high "cache misses" or "cache line bounces".
 *
 * Fix: pad each counter to 128 bytes (2× cache line), or use @jdk.internal.vm.annotation.Contended
 *      (requires --add-opens or -XX:-RestrictContended).
 */
public class FalseSharing implements Scenario {

    // BAD: two longs next to each other → same cache line
    static class BadCounters {
        volatile long a = 0;
        volatile long b = 0;
    }

    // GOOD: each counter on its own cache line (64 bytes = 8 longs)
    static class GoodCounters {
        volatile long a = 0;
        long p1, p2, p3, p4, p5, p6, p7 = 0; // padding
        volatile long b = 0;
    }

    private static final long ITERATIONS = 500_000_000L;

    @Override public String name() { return "false-sharing"; }

    @Override public String description() {
        return "Two threads increment adjacent volatile longs — cache line ping-pong";
    }

    @Override public String jfrHint() {
        return """
            JFR → Method Profiling: incrementA() and incrementB() appear in hot methods
            even though they do only a single volatile write each.
            Compare wall-clock time of BadCounters vs GoodCounters runs.
            False sharing is often invisible in pure JFR — use Linux `perf stat`
            and look for "cache-misses" and "LLC-store-misses" being abnormally high.
            Rule of thumb: if two threads both write to different fields of the same
            object at high frequency, suspect false sharing.
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[false-sharing] BAD run (shared cache line)...");
        long bad = runBad();
        System.out.println("[false-sharing] GOOD run (padded cache lines)...");
        long good = runGood();
        System.out.printf("[false-sharing] bad=%dms  good=%dms  speedup=%.1fx%n",
            bad, good, (double) bad / good);
    }

    private long runBad() throws Exception {
        BadCounters c = new BadCounters();
        return time(
            () -> { for (long i = 0; i < ITERATIONS; i++) c.a++; },
            () -> { for (long i = 0; i < ITERATIONS; i++) c.b++; }
        );
    }

    private long runGood() throws Exception {
        GoodCounters c = new GoodCounters();
        return time(
            () -> { for (long i = 0; i < ITERATIONS; i++) c.a++; },
            () -> { for (long i = 0; i < ITERATIONS; i++) c.b++; }
        );
    }

    private long time(Runnable r1, Runnable r2) throws Exception {
        long start = System.currentTimeMillis();
        Thread t1 = new Thread(r1, "FalseSharing-T1");
        Thread t2 = new Thread(r2, "FalseSharing-T2");
        t1.start(); t2.start();
        t1.join(); t2.join();
        return System.currentTimeMillis() - start;
    }
}
