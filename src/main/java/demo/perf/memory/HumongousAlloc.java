package demo.perf.memory;

import demo.perf.Scenario;

/**
 * Scenario: Allocating arrays larger than G1GC region size (typically 1–32 MB).
 * G1GC places them directly in "Humongous" regions, causing:
 *   - Fragmentation (humongous objects occupy full regions)
 *   - More frequent concurrent marking cycles
 *   - Potential premature Full GC
 *
 * JFR view: GC Events → filter by "G1 Humongous Allocation" event type.
 *           Each event shows the object size and stack trace (who allocated it).
 *
 * Fix: avoid large monolithic arrays — use streaming, chunked reads,
 *      or BufferedReader/NIO channels. Alternatively tune -XX:G1HeapRegionSize.
 */
public class HumongousAlloc implements Scenario {

    // 4 MB per array — exceeds default G1 region size of 1-2 MB for small heaps
    private static final int CHUNK_SIZE = 4 * 1024 * 1024;

    @Override public String name() { return "humongous-alloc"; }

    @Override public String description() {
        return "Allocates 4 MB byte[] arrays — triggers G1 Humongous regions";
    }

    @Override public String jfrHint() {
        return """
            JFR → GC Events: look for "G1 Humongous Allocation" events.
            Each shows size, source stack, and whether allocation succeeded.
            Also watch Heap summary: Old Gen grows even though objects are short-lived,
            because Humongous regions are collected only during Full GC or concurrent cycle.
            Run with: -Xmx256m -XX:+UseG1GC -XX:G1HeapRegionSize=1m
            to make humongous allocation more visible.
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[humongous-alloc] Allocating 4MB arrays for 20s...");
        System.out.println("[humongous-alloc] Use -Xmx256m -XX:+UseG1GC for maximum effect.");
        long deadline = System.currentTimeMillis() + 20_000;
        int count = 0;
        long sink = 0;
        while (System.currentTimeMillis() < deadline) {
            byte[] big = new byte[CHUNK_SIZE]; // humongous allocation
            big[0] = 1;
            big[CHUNK_SIZE - 1] = 2;
            sink += big[0] + big[CHUNK_SIZE - 1]; // prevent elimination
            count++;
            Thread.sleep(10); // ~100 humongous allocs/sec
        }
        System.out.println("[humongous-alloc] " + count + " humongous allocations, sink=" + sink);
    }
}
