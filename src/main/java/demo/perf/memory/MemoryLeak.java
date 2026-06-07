package demo.perf.memory;

import demo.perf.Scenario;
import java.util.ArrayList;
import java.util.List;

/**
 * Scenario: Classic memory leak — static collection accumulates objects, GC can't collect them.
 *
 * JFR view: Memory / Heap → Heap Usage over time (grows monotonically).
 *           GC events: GC runs more and more frequently, heap never shrinks back.
 *           Old Gen occupancy approaches max → eventually OutOfMemoryError.
 *
 * Fix: bounded cache (LinkedHashMap with removeEldestEntry), WeakHashMap,
 *      or explicit eviction / lifecycle management.
 */
public class MemoryLeak implements Scenario {

    // Simulates a "cache" that nobody ever evicts from
    private static final List<byte[]> LEAK = new ArrayList<>();

    @Override public String name() { return "memory-leak"; }

    @Override public String description() {
        return "Static list accumulates 1 KB chunks — heap grows until OOM";
    }

    @Override public String jfrHint() {
        return """
            JFR → Memory tab: Heap Usage graph rises monotonically.
            GC Events: successive GC runs can't reclaim Old Gen — each GC
            pause takes longer as heap fills up.
            JFR → Allocation Profiling: byte[] allocated from MemoryLeak.run().
            Look for objects surviving multiple GC cycles in the Old Gen.
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[memory-leak] Leaking 1 KB/ms for 30s (watch heap grow in JMC)...");
        System.out.println("[memory-leak] Run with -Xmx256m to see OOM faster.");
        long deadline = System.currentTimeMillis() + 30_000;
        int chunks = 0;
        while (System.currentTimeMillis() < deadline) {
            LEAK.add(new byte[1024]);  // 1 KB, never released
            chunks++;
            if (chunks % 5_000 == 0) {
                long used = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
                System.out.printf("[memory-leak] %d chunks, heap used: %d MB%n", chunks, used / 1024 / 1024);
            }
            Thread.sleep(1);
        }
        System.out.println("[memory-leak] Leaked " + chunks + " KB total");
        LEAK.clear(); // too late in production — you never get here
    }
}
