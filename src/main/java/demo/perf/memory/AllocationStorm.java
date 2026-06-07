package demo.perf.memory;

import demo.perf.Scenario;
import java.util.ArrayList;
import java.util.List;

/**
 * Scenario: Creating millions of short-lived objects at a high rate.
 * Objects die quickly (GC can collect them) but allocation rate is so high
 * that GC runs constantly, stealing CPU from application threads.
 *
 * JFR view: GC Events — dozens of Young Gen GC runs per second.
 *           Allocation Profiling: DataPoint[] at top.
 *           Method Profiling: significant time in GC-related methods.
 *
 * Fix: object pooling, reuse buffers, value types (future Java),
 *      or redesign to avoid per-request object creation.
 */
public class AllocationStorm implements Scenario {

    record DataPoint(long timestamp, double x, double y, double z, String label) {}

    @Override public String name() { return "allocation-storm"; }

    @Override public String description() {
        return "Creates ~5M DataPoint objects/sec — GC goes berserk";
    }

    @Override public String jfrHint() {
        return """
            JFR → GC Events: count the number of Young GC events in 10s.
            You'll see 50-200+ minor GCs. Each takes 1-5ms but they add up.
            JFR → Allocation Profiling (TLAB allocations):
              DataPoint and String dominate the top-N list.
            JFR → GC Configuration: check allocation rate (MB/s).
            Fix: reuse a DataPoint[] ring buffer instead of new on each iteration.
            """;
    }

    @Override public void run() throws Exception {
        System.out.println("[allocation-storm] Allocating DataPoints for 20 seconds...");
        long deadline = System.currentTimeMillis() + 20_000;
        long count = 0;
        while (System.currentTimeMillis() < deadline) {
            List<DataPoint> batch = new ArrayList<>(1000);
            for (int i = 0; i < 1_000; i++) {
                // Each DataPoint + String label → 2 heap objects per iteration
                batch.add(new DataPoint(System.nanoTime(), i * 0.1, i * 0.2, i * 0.3, "point-" + i));
            }
            count += batch.size();
            // batch goes out of scope → GC must collect 1000 objects
        }
        System.out.println("[allocation-storm] allocated " + count + " points");
    }
}
