package demo.perf.memory;

import demo.perf.Scenario;
import java.util.*;

/**
 * Scenario: Intermediate objects from a "fluent" processing pipeline die young.
 * GC is busy but no individual allocation site is obviously wrong —
 * the problem is the overall design, not one line.
 *
 * JFR view: GC Events: high frequency of Young GC, allocation rate > 500 MB/s.
 *           CPU Usage: GC threads consuming 20-40% alongside app threads.
 *           Allocation Profiling: many small String/ArrayList allocations.
 *
 * Fix: reuse data structures across iterations; avoid building intermediate
 *      collections just to aggregate them. Streaming pipelines with collectors
 *      also allocate — consider manual loops with pre-allocated arrays.
 */
public class GcPressure implements Scenario {

    @Override public String name() { return "gc-pressure"; }

    @Override public String description() {
        return "Stream pipeline creates intermediate collections every call";
    }

    @Override public String jfrHint() {
        return """
            JFR → GC Events: check "Allocation Rate" in the summary panel.
            > 300 MB/s is a warning sign. Also look at GC CPU time vs wall clock.
            Allocation Profiling will show ArrayList, String[], Object[] from
            stream internals scattered across the call stack.
            Tip: JFR → Method Profiling may show significant time in GC helpers
            like allocateTLAB() — that means GC can't keep up.
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[gc-pressure] Running stream-heavy workload for 20 seconds...");
        Random rng = new Random(1);
        long deadline = System.currentTimeMillis() + 20_000;
        long result = 0;
        int iters = 0;
        while (System.currentTimeMillis() < deadline) {
            result += processChunk(rng);
            iters++;
        }
        System.out.println("[gc-pressure] " + iters + " iterations, result=" + result);
    }

    private long processChunk(Random rng) {
        // Creates ~10 intermediate collections/arrays per call
        List<String> raw = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            raw.add("user:" + rng.nextInt(10_000) + ":score:" + rng.nextInt(100));
        }
        return raw.stream()
            .filter(s -> s.contains(":score:"))
            .map(s -> s.split(":"))          // array per element
            .filter(a -> Integer.parseInt(a[3]) > 50)
            .mapToLong(a -> Long.parseLong(a[1]))
            .sum();
    }
}
